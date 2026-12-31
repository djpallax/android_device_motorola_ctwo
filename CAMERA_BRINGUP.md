# CTWO camera bring-up

## TEST92 runtime status

The device owner reports that camera operation works on crDroid 13.2 with the
TEST92 kernel and the CTWO `s2idle` mitigation. This is an owner-reported
runtime result; the report did not specify every app, lens or capture mode.
Fingerprint-on-display was also reported working on TEST92 and must remain
unaffected by camera work.

The mitigation selects `s2idle` after boot in
`device/motorola/sm8635-common/init/init.sm8635.s2idle.sh`. It is a working
mitigation for the observed deep-suspend camera failure, not a definitive
repair of the GPI DMA driver. It changes the suspend mode, so suspend
residency, battery consumption and wake behavior need separate evaluation.

## Evidence and limits

Before the mitigation, a TEST92 trace recorded a GPII1 event-channel
allocation timeout during resume, followed by `a80000.i2c` error `-5`, a
front-sensor `cam_vana` voltage-setting failure, and CameraProvider aborting
in `CamX::SensorNode::AcquireDevice`. CameraService subsequently reported zero
camera devices. Earlier ISP SOF and CDM completion events showed activity,
but do not by themselves establish successful frame delivery. The underlying
reason for the GPI completion failure is not yet established.

The exact stock post-boot scripts are retained as proprietary payloads. The
active mitigation does not execute their CPU, WALT, zram or memory tuning.
CamX, CHI, Aperture and MotoCamera remain part of the integration; no claim is
made here that every application or camera mode has been validated.

## Pending validation

- Test each unverified lens and front camera, and record the application and
  physical sensor used. Test still capture, video, zoom and any other modes
  separately; do not infer them from the general camera success report.
- Test repeated camera use before and after suspend and wake, including a
  longer idle period. Measure s2idle residency and battery consumption.
- Check for recurring GPI/I2C errors, sensor power failures, provider restarts
  and frame-delivery failures. Capture evidence before changing drivers.
- Keep the GPI driver root cause open until a transaction-correlated failure
  and a tested driver correction establish it independently of the workaround.
