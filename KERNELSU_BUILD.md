# KernelSU v3.3.2 rebuild (Samsung KDP/RKP/DEFEX)

This repository keeps the SamTimer app source together with the KernelSU
v3.3.2 tree used to build the bundled daemon/module.

## Layout

- `app/` — SamTimer Android app. `app/src/main/jniLibs/arm64-v8a/libtimer.so`
  and `libksud.so` are the payloads Gradle packages into the APK.
- `kernelsu/` — KernelSU v3.3.2 source with the Samsung KDP/RKP/DEFEX changes
  applied (rebased from `patches/samsung-3.3.1.patch` onto v3.3.2).
- `patches/samsung-3.3.1.patch` — the Samsung KDP/RKP/DEFEX patch used as the
  rebase base (upstream against KernelSU v3.3.1).

## Build targets

- Kernel module: KMI `android14-6.1`, DDK `android14-6.1-20260828`, built with
  the Samsung KDP/RKP/DEFEX config and `CONFIG_KSU_SAMSUNG_NO_PATCH_TEXT=y`
  (Exynos 2400 panics on live text patching on this target).
- Daemon: `ksud` built for `aarch64-linux-android` from `kernelsu/userspace/ksud`,
  with `userspace/ksud/bin/aarch64/android14-6.1_kernelsu.ko` present so the
  module is embedded.
- The module keeps the DDK `UTS_RELEASE` vermagic; `ksuinit::load_module()`
  rewrites it to the running kernel's required value at late-load time.

## Built artifact hashes (2026-12-17)

| Artifact | Size | SHA-256 |
| --- | ---: | --- |
| `kernel/kernelsu.ko` module | 7,789,536 | `0e005e0abefeca36a8d2d26ab4cdd0d46b106c95a05e56074ed57d368e1c0f70` |
| `ksud` daemon / `libksud.so` | 7,792,712 | `a8bb0954b2599e91cebdb2e9e60d296d38d08ac5bdc5637b6a1a99c0a6873eab` |
| `libtimer.so` (exploit) | 2,309,224 | `b8d82890497896dbf0eff28ff36c9f53adf170143d240cdc8cc79d26c0084b14` |

KSU version code: `32767`; daemon version string: `3.3.2`; manager package
`me.weishu.kernelsu`.

## Known issue

On this device (SM-A556E, Exynos 1480) the v3.3.2 build roots reliably on a
fresh boot, but the exploit/plant stage fails more often when re-rooting while
the v3.3.2 module is already live (compared with the previous working build).
`libtimer.so` and `offsets.h` are byte-identical between the builds; only the
KernelSU module/daemon differs. Investigation is focused on v3.3.2's new
SELinux inode hooks and tracepoint-related state affecting the exploit's
tracefs-based plant primitive while the module is resident.
