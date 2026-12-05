# Blabber's value rules that both the renderer and the assertions apply, so that a value the assertions refuse is
# never rendered into the store. Messages name the option, never its value.
{ lib }:
let
  context = "smind.hm.services.agentic";
  defaultPorts = { https = 443; http = 80; };
  maxPort = 65535;
  originPattern = "(https?)://([a-z0-9.-]+)(:([1-9][0-9]{0,4}))?";
in
{
  inherit originPattern defaultPorts;
  # The server's canonical origin: http(s), a lowercase host, no path, query or user information, no default port.
  origin = {
    admits = url:
      let match = builtins.match originPattern url;
      in match != null && (builtins.elemAt match 3 == null
        || (lib.toInt (builtins.elemAt match 3) <= maxPort && lib.toInt (builtins.elemAt match 3) != defaultPorts.${builtins.elemAt match 0}));
    message = "${context}: urls.blabber must be a canonical origin, scheme://host[:port] with a lowercase host, no path and no default port: the browser's Origin is compared with it.";
  };
  # The shared database runtime's form (JdbcConfig.validate), checked before rendering.
  jdbcUrl = {
    admits = url: builtins.match "jdbc:postgresql://[^/?#@[:space:]]+/[^?#@[:space:]]+" url != null;
    message = "${context}: blabber.database.jdbcUrl must be jdbc:postgresql://HOST[:PORT]/DATABASE without user information, query or fragment: the password comes from database.passwordFile, never from the URL.";
  };
  # Stricter than the server, which admits a query: the module cannot tell a key in a query from a parameter.
  operationUrl = {
    admits = url: builtins.match "https?://[^/?#@[:space:]]+(/[^?#@[:space:]]*)?" url != null;
    message = "${context}: blabber.retrieval.embedding.operationUrl must be an http(s) URL without user information, query or fragment: a key comes from retrieval.embedding.credentialFile, never from the URL.";
  };
  # The operation's key is sent to the manifest's address too: no user information, query or fragment either (the
  # query as for the operation). User information is part of the authority, which ends at the first `/`; an `@` in the
  # path is none and is admitted.
  manifestUrl = {
    admits = url: builtins.match "https?://[^/?#@[:space:]]+(/[^?#[:space:]]*)?" url != null;
    message = "${context}: blabber.retrieval.embedding.manifestUrl must be an http(s) URL without user information, query or fragment: a key comes from retrieval.embedding.credentialFile, never from the URL.";
  };
}
