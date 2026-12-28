#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0

"""Create slot-A recovery-only vbmeta for the CTWO A171SUVH.42-20-1 baseline."""

import argparse
import hashlib
from pathlib import Path
import sys


# Use the workspace's AVB implementation without creating caches in shared sources.
sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parents[4] / 'external/avb'))
import avbtool


STOCK_METADATA_SHA256 = {
    'vbmeta': '58c35ceefac1467e83e8cbef8e9ff6222cd34e563ed3fd22948d6a431c7519de',
    'vbmeta_system': 'fe0896eb4bc42715db53afd2ffc3b1dedb6c0a57f94abb92a2ef3c2e4a9773f0',
}
BOOT_PARTITION_SIZES = {
    'boot': 96 << 20,
    'init_boot': 8 << 20,
    'vendor_boot': 96 << 20,
    'recovery': 128 << 20,
    'dtbo': 24 << 20,
}
ROOT_ROLLBACK_INDEX = 31
VBMETA_PARTITION_SIZE = 64 << 10
OUTPUT_NAME = 'vbmeta-ctwo-recovery-only.img'


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read_vbmeta(blob):
    header = avbtool.AvbVBMetaHeader(blob[:avbtool.AvbVBMetaHeader.SIZE])
    auxiliary = header.SIZE + header.authentication_data_block_size
    start = auxiliary + header.descriptors_offset
    descriptors = avbtool.parse_descriptors(blob[start:start + header.descriptors_size])
    start = auxiliary + header.public_key_offset
    key = blob[start:start + header.public_key_size]
    return header, descriptors, key


def stock_metadata(stock_dir, name):
    blob = (stock_dir / f'{name}.img').read_bytes()
    require(hashlib.sha256(blob).hexdigest() == STOCK_METADATA_SHA256[name],
            f'{name}.img does not match the pinned stock firmware')
    header, descriptors, public_key = read_vbmeta(blob)
    require(avbtool.verify_vbmeta_signature(header, blob), f'Invalid stock {name} signature')
    require((header.rollback_index, header.rollback_index_location, header.flags) == (31, 0, 0),
            f'Unexpected stock {name} rollback index, location or flags')
    return header, descriptors, public_key


def replacement_descriptors(boot_dir):
    replacements = {}
    properties = []
    minor_version = 0
    for name, capacity in BOOT_PARTITION_SIZES.items():
        image = avbtool.ImageHandler(str(boot_dir / f'{name}.img'), read_only=True)
        footer, header, descriptors, size = avbtool.Avb()._parse_image(image)
        require(size == capacity, f'{name}.img does not match the stock partition size')
        require(footer is not None and header.flags == 0, f'Invalid AVB footer for {name}')
        hashes = [d for d in descriptors if isinstance(d, avbtool.AvbHashDescriptor)]
        require(len(hashes) == 1, f'Expected one hash descriptor for {name}')
        desc = hashes[0]
        require(desc.partition_name == name and desc.flags == 0 and desc.hash_algorithm == 'sha256'
                and len(desc.digest) == 32 and desc.image_size == footer.original_image_size
                and 0 < desc.image_size <= footer.vbmeta_offset < size,
                f'Invalid {name} hash descriptor')
        require(desc.verify(str(boot_dir), '.img', {}, image, False), f'{name}.img hash mismatch')
        replacements[name] = desc
        for prop in descriptors:
            if prop is desc:
                continue
            require(isinstance(prop, avbtool.AvbPropertyDescriptor)
                    and prop.key.startswith(f'com.android.build.{name}.'),
                    f'Unexpected descriptor in {name}.img')
            require(all(old.key != prop.key for old in properties), f'Duplicate property {prop.key}')
            properties.append(prop)
        minor_version = max(minor_version, header.required_libavb_version_minor)
    return replacements, properties, minor_version


def make_vbmeta(args):
    stock_header, stock_descriptors, stock_key = stock_metadata(args.stock_dir, 'vbmeta')
    _, _, system_key = stock_metadata(args.stock_dir, 'vbmeta_system')
    chain, = [d for d in stock_descriptors if isinstance(d, avbtool.AvbChainPartitionDescriptor)]
    require((chain.partition_name, chain.rollback_index_location, chain.flags) == ('vbmeta_system', 2, 0)
            and chain.public_key == system_key, 'Stock vbmeta_system chain mismatch')
    pvmfw, = [d for d in stock_descriptors if isinstance(d, avbtool.AvbHashDescriptor)
              and d.partition_name == 'pvmfw']
    require(pvmfw.verify(str(args.stock_dir), '.img', {}, None, False), 'Stock pvmfw hash mismatch')

    replacements, properties, minor_version = replacement_descriptors(args.boot_dir)
    replaced_prefixes = tuple(f'com.android.build.{name}.' for name in replacements)
    descriptors = []
    for desc in stock_descriptors:
        if isinstance(desc, avbtool.AvbHashDescriptor) and desc.partition_name in replacements:
            descriptors.append(replacements.pop(desc.partition_name))
        elif not (isinstance(desc, avbtool.AvbPropertyDescriptor)
                  and desc.key.startswith(replaced_prefixes)):
            descriptors.append(desc)
    require(not replacements, f'No stock descriptor for {", ".join(replacements)}')
    descriptors.extend(properties)

    with avbtool.load_public_key(str(args.key)) as key:
        require(key.num_bits in (2048, 4096), 'Expected an RSA-2048 or RSA-4096 AVB key')
        public_key = key.encode()
        algorithm = f'SHA256_RSA{key.num_bits}'
    require(public_key != stock_key, 'Supply the project recovery signing key')

    # avbtool's CLI merges all properties from input images. Pass the selected
    # descriptors directly to avoid carrying stock properties for replaced images.
    blob = avbtool.Avb()._generate_vbmeta_blob(
        algorithm_name=algorithm, key_path=str(args.key), public_key_metadata_path=None,
        descriptors=descriptors, chain_partitions_use_ab=None, chain_partitions_do_not_use_ab=None,
        rollback_index=ROOT_ROLLBACK_INDEX, flags=0, rollback_index_location=0,
        props=None, props_from_file=None, kernel_cmdlines=None, setup_rootfs_from_kernel=None,
        ht_desc_to_setup=None, include_descriptors_from_image=None, signing_helper=None,
        signing_helper_with_files=None, release_string=None, append_to_release_string=None,
        required_libavb_version_minor=max(minor_version, stock_header.required_libavb_version_minor),
    )
    header, actual, embedded_key = read_vbmeta(blob)
    require(avbtool.verify_vbmeta_signature(header, blob) and embedded_key == public_key,
            'Generated signature or public key failed verification')
    require((header.rollback_index, header.rollback_index_location, header.flags)
            == (ROOT_ROLLBACK_INDEX, 0, 0),
            'Generated rollback index, location or flags differ from the recovery policy')
    require([desc.encode() for desc in actual] == [desc.encode() for desc in descriptors],
            'Generated descriptors differ from the recovery policy')
    require(len(blob) <= VBMETA_PARTITION_SIZE, 'Generated image exceeds the vbmeta partition size')

    output = args.output_dir / OUTPUT_NAME
    with output.open('xb') as f:
        f.write(blob.ljust(VBMETA_PARTITION_SIZE, b'\0'))
    print(f'{output} ({algorithm}, root rollback index {ROOT_ROLLBACK_INDEX}, location 0)')
    print(f'AVB public key SHA-256: {hashlib.sha256(public_key).hexdigest()}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--stock-dir', required=True, type=Path, help='Unmodified stock firmware directory')
    parser.add_argument('--boot-dir', required=True, type=Path, help='Directory with the five AVB-footed boot images')
    parser.add_argument('--key', required=True, type=Path, help='Project AVB RSA private key kept outside source control')
    parser.add_argument('--output-dir', required=True, type=Path, help='Existing directory for the recovery-only output')
    args = parser.parse_args()
    try:
        make_vbmeta(args)
    except (OSError, ValueError, avbtool.AvbError) as error:
        parser.exit(1, f'{error}\n')


if __name__ == '__main__':
    main()
