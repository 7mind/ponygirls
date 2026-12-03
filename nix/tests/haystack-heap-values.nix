# Values of the heap bound (maxHeapMb, megabytes) by what the modules' option admits. The evaluation checks evaluate the
# option on each, and haystack-module-config gives each to the native executable as `-Xmx<n>m`: it must take every
# admitted value and refuse the values under `executableRefuses`, the ones the option refuses for the executable's
# sake (the image's heap address space ends at 32 GB). The values under `moduleOnly` the executable takes and the
# option refuses: no server runs in so little.
rec {
  admitted = [ 32 256 4096 32768 ];
  executableRefuses = [ 32769 1048576 ];
  moduleOnly = [ 0 1 31 ];
  refused = executableRefuses ++ moduleOnly ++ [ (-1) ];
}
