# MCP's existing proxy-level transport failure. First-party API outages have no payload.
{ }:
{
  unavailableJson = builtins.toJSON {
    code = "unavailable";
    message = "service unavailable";
    spans = [ ];
    currentRevision = null;
  };
}
