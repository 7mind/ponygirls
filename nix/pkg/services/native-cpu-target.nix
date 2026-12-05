# The CPU target of the native executables of Haystack, Manure and Blabber (owner decision Q242): a machine type
# (`native-image -march`) and CPU features added to it (`-H:CPUFeatures`). The names are those of the pinned toolchain,
# GraalVM CE 25.5.5.0.3: its `native-image -march=list` and JVMCI's enums jdk.vm.ci.amd64.AMD64.CPUFeature and
# jdk.vm.ci.aarch64.AArch64.CPUFeature. `native` is not offered: it follows the CPU of whichever machine builds the
# derivation, so one derivation would yield different executables. Chronicle's and Rites' executables do not use this.
{ lib }:
let
  architectures = {
    x86_64 = {
      machines = [ "compatibility" "x86-64" "x86-64-v1" "x86-64-v2" "x86-64-v3" "x86-64-v4" "haswell" "skylake" "skylake-avx512" ];
      features = [
        "CX8" "CMOV" "FXSR" "HT" "MMX" "AMD_3DNOW_PREFETCH" "SSE" "SSE2" "SSE3" "SSSE3" "SSE4A" "SSE4_1" "SSE4_2" "POPCNT"
        "LZCNT" "TSC" "TSCINV" "TSCINV_BIT" "AVX" "AVX2" "AES" "ERMS" "CLMUL" "BMI1" "BMI2" "RTM" "ADX" "AVX512F"
        "AVX512DQ" "AVX512PF" "AVX512ER" "AVX512CD" "AVX512BW" "AVX512VL" "SHA" "FMA" "VZEROUPPER" "AVX512_VPOPCNTDQ"
        "AVX512_VPCLMULQDQ" "AVX512_VAES" "AVX512_VNNI" "FLUSH" "FLUSHOPT" "CLWB" "AVX512_VBMI2" "AVX512_VBMI" "HV"
        "SERIALIZE" "RDTSCP" "RDPID" "FSRM" "GFNI" "AVX512_BITALG" "F16C" "PKU" "OSPKE" "CET_IBT" "CET_SS" "AVX512_IFMA"
        "AVX_IFMA" "APX_F" "SHA512" "AVX512_FP16" "AVX10_1" "AVX10_2"
      ];
      # x86-64 level 3 with the SHA extensions: AMD Zen and later, Intel Ice Lake and later. The SHA extensions are what
      # makes the toolchain use its fast SHA-256 code, which the PBKDF2 of a password sign-in spends its time in.
      default = { march = "x86-64-v3"; features = [ "SHA" ]; };
    };
    aarch64 = {
      machines = [ "compatibility" "armv8-a" "armv8.1-a" ];
      features = [ "FP" "ASIMD" "EVTSTRM" "AES" "PMULL" "SHA1" "SHA2" "CRC32" "LSE" "DCPOP" "SHA3" "SHA512" "SVE" "PACA" "SVEBITPERM" "SVE2" "A53MAC" "FPHP" "ASIMDHP" ];
      default = compatibility;
    };
  };
  # The oldest baseline of either architecture.
  compatibility = { march = "compatibility"; features = [ ]; };
  architectureOf = platform:
    if platform.isx86_64 then architectures.x86_64
    else if platform.isAarch64 then architectures.aarch64
    else throw "native CPU target: the toolchain builds native executables for x86-64 and AArch64 only, not ${platform.system}";
  check = platform: target:
    let
      architecture = architectureOf platform;
      unknown = lib.subtractLists architecture.features target.features;
    in
    assert lib.assertMsg (lib.attrNames target == [ "features" "march" ])
      "native CPU target: { march; features; } expected, got the attributes ${lib.concatStringsSep ", " (lib.attrNames target)}";
    assert lib.assertMsg (builtins.elem target.march architecture.machines)
      "native CPU target: march \"${target.march}\" is not a machine type of ${platform.system}; one of ${lib.concatStringsSep ", " architecture.machines} (never native: it follows the building machine's CPU)";
    assert lib.assertMsg (unknown == [ ])
      "native CPU target: unknown CPU features of ${platform.system}: ${lib.concatStringsSep ", " unknown}; the toolchain knows ${lib.concatStringsSep " " architecture.features}";
    assert lib.assertMsg (lib.unique target.features == target.features)
      "native CPU target: features must not repeat one (${lib.concatStringsSep "," target.features})";
    target;
in
{
  inherit compatibility;
  machinesFor = platform: (architectureOf platform).machines;
  featuresFor = platform: (architectureOf platform).features;
  defaultFor = platform: (architectureOf platform).default;
  # The native-image flags of a target, after it has been checked for `platform` (evaluation fails with a message).
  flagsFor = platform: target:
    let checked = check platform target;
    in [ "-march=${checked.march}" ] ++ lib.optional (checked.features != [ ]) "-H:CPUFeatures=${lib.concatStringsSep "," checked.features}";
}
