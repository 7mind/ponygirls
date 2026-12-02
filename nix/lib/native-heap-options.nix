# The heap bound of a service's native executable (a GraalVM native image), for the services' modules of both families.
# The executable takes the bound as an argument before its command: `haystack-server -Xmx256m serve CONFIG.json`
# (haystack/server/README.md, "The native executable"). Null renders no argument, so that a deployment that does not
# set the option runs the command line it ran before the option existed.
{ lib }:
let
  # Below this the executable does not serve: measured, a server on an empty store keeps about 20 MB of heap in use.
  minMb = 32;
  # The executable refuses a larger bound: its image addresses a heap of 32 GB at the most (compressed references).
  maxMb = 32768;
in
{
  inherit minMb maxMb;
  # `units`: the units the bound is applied to, as the family names them. `sizing`: where the store's rule is said.
  option = { units, sizing }: lib.mkOption {
    type = lib.types.nullOr (lib.types.ints.between minMb maxMb);
    default = null;
    example = 512;
    description = ''
      The largest heap of the native server, in megabytes of 2^20 bytes: the argument `-Xmx<n>m` before the command of
      ${units}. Null (the default) gives no argument: the executable then takes up to 80 % of the memory it sees (of the
      machine, or of the unit's control group if that has a bound), and what its heap took stays resident. The bound is
      of the heap alone: the process is larger by what it holds outside it (about 45 MB on an empty store). ${sizing} A
      heap that is too small ends the process with an out-of-memory error (the unit fails, and the server's is started
      again); nothing is lost by that.
    '';
  };
  # The executable's arguments before its command.
  arguments = megabytes: lib.optional (megabytes != null) "-Xmx${toString megabytes}m";
}
