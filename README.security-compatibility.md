# CTWO Thales compatibility experiment

The current CTWO configuration temporarily omits the Thales StrongBox and
Weaver HAL instances and does not start their services. It also stops
advertising the StrongBox keystore feature. This is a controlled compatibility
workaround based on djpallax's CTWO bring-up work, not a fix for the underlying
Thales response or Gatekeeper failure.

TEE KeyMint, Gatekeeper, eSE1 and Goodix remain configured; credential
verification and SELinux enforcement must not be bypassed. The profile
selection and verification checks remain in place.

While this workaround is active, StrongBox-backed keys are unavailable and
credentials protected by Weaver may not unlock. Keys or credential protectors
created while it is active may not behave identically after restoring the
services. Restoring the declarations and service startup does not guarantee
that all intervening state will remain compatible. Preserve a recovery path;
do not reset credential storage as part of this workaround.

The device owner reported that fingerprint-on-display works on TEST92. This
confirms the reported fingerprint behavior, not StrongBox, Weaver, shared
secret negotiation, attestation or credential storage health. The exact
runtime state of those services must be checked separately.

On the inspected TEST92 runtime (build incremental 1798677684, SKU dneu),
the fingerprint service was found, SELinux was enforcing, and neither the
Weaver/default nor StrongBox KeyMint service was found. The QTI TEE KeyMint
and Gatekeeper processes were running. Process presence alone does not prove
Binder registration, a successful TEE transaction, or attestation health.

To reverse the workaround, revert its isolated commit and rebuild using the
same verified firmware profile. Validate service registration, genuine
hardware-backed attestation and credential access without recording
credentials, tokens, challenges or secure-storage contents.
