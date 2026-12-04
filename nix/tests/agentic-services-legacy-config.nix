# Synthetic legacy deployment binding: the common binding of the test files that evaluate the agentic services stack.
{ pkgs, ... }:
{
  smind.hm.services.agentic = {
    enable = true;
    unitPrefix = "ivm";
    stateDirectory = "/home/alice/.local/state/ivm-services";
    setupDependencies = [ "agenix.service" ];
    host = {
      hostname = "services.example.test";
      address = "100.64.0.2";
      scheme = "https";
      loopbackAlias = true;
    };
    tls = {
      certificateFile = "/var/lib/ivm-services-tls/cert.pem";
      keyFile = "/var/lib/ivm-services-tls/key.pem";
    };
    crawl4ai = {
      tokenFile = "/run/secrets/crawl4ai-api-token";
      package = pkgs.hello;
    };
    haystack = {
      database = { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/haystack"; passwordFile = "/run/secrets/haystack-database"; readinessUnit = "ponygirls-database-haystack.service"; };
      package = pkgs.hello;
      agentTokenFile = "/run/secrets/ivm-haystack-agent-token";
      activityProjectId = "team-activity";
      legacyHosts = [ "legacy.services.example.test" ];
      legacyOrigins = [ "http://legacy.services.example.test:8085" ];
      insecureHttpOrigins = [ "http://legacy.services.example.test:8085" ];
    };
    manure = {
      database = { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/manure"; passwordFile = "/run/secrets/manure-database"; readinessUnit = "ponygirls-database-manure.service"; };
      package = pkgs.hello;
      agentTokenFile = "/run/secrets/ivm-manure-agent-token";
      legacyOrigins = [ "http://legacy.services.example.test:8086" ];
      allowInsecureHttp = true;
    };
    static = {
      publishTokenFile = "/run/secrets/ivm-static-publish-token";
      authRealm = "ivm publish";
      listingPath = "/.ivm-list/";
    };
  };
}
