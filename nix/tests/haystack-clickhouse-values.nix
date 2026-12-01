# Values of the members of a ClickHouse section by the server's verdict (haystack.Config: java.net.URI and the port's
# range, ponygirls.clickhouse.Endpoint.validate, the start wait's range). The modules' rules
# (nix/lib/service-clickhouse-options.nix: `url.admits` and the option types) are evaluated on each of them by the
# evaluation checks, and haystack-module-config gives each to the native check-config: a value the two judge
# differently fails one of the checks, except the ones listed under `serverOnly`. The password in a URL is synthetic.
let
  repeated = count: character: builtins.concatStringsSep "" (builtins.genList (_: character) count);
in
{
  url = {
    admitted = [
      "http://127.0.0.1:18123"
      "https://clickhouse.example.net"
      "http://localhost:8123/"
      "http://clickhouse:8123"
      "http://A-b.C"
      "http://a.b.c."
      "http://1a.b:65535"
      "http://123:1"
      "http://010.1.1.1"
      # No digits after the colon is no port; leading zeros are read as a decimal number.
      "http://host:"
      "http://host:/"
      "http://host:08123"
      "http://[::1]:8123"
      "http://[::]"
      "http://[1:2:3:4:5:6:7:8]"
      "http://[::ffff:1.2.3.4]:1"
      "http://[1:2:3:4:5:6:1.2.3.4]"
      "http://[fe80::1%eth0]:8123"
    ];
    refused = [
      # Not http or https; the scheme is compared as written.
      "clickhouse://127.0.0.1:9000"
      "ftp://host"
      "HTTP://host"
      "host:8123"
      "//host:8123"
      ""
      # User information: a password belongs in the password file.
      "http://haystack:synthetic-secret@127.0.0.1:18123"
      "http://haystack@127.0.0.1:18123"
      # A path, a query, a fragment.
      "http://host:8123/path"
      "http://host:8123//"
      "http://host:8123/?database=haystack"
      "http://host?x"
      "http://host:8123?"
      "http://host#f"
      "http://host/#"
      # A port outside 1 to 65535, or not a number.
      "http://host:0"
      "http://host:000"
      "http://host:65536"
      "http://host:99999999999"
      "http://host:80x"
      "http://host:-1"
      # No host, or a host java.net.URI does not read as one.
      "http://"
      "http:///"
      "http://:8123"
      "http://click_house:8123"
      "http://a..b"
      "http://-a"
      "http://a-"
      "http://1.2.3"
      "http://256.1.1.1"
      "http://1.2.3.4.5"
      "http://a.1b"
      "http://ho st"
      " http://host"
      "http://host "
      "http://[::1"
      "http://[]"
      "http://[::1]x"
      "http://[1:2:3:4:5:6:7]"
      "http://[1:2:3:4:5:6:7:8:9]"
      "http://[1:2:3:4:5:6:7::8]"
      "http://[1::2::3]"
      "http://[::12345]"
      "http://[::g]"
      "http://[1:2.3.4.5::]"
      "http://[1.2.3.4]"
      "http://[::1%]"
    ];
  };
  # A name the engine writes into statements unquoted: letters, digits and underscores, at most 64 characters.
  database = {
    admitted = [ "haystack" "Haystack_1" "_" (repeated 64 "a") ];
    refused = [ "" "hay-stack" "hay stack" "1haystack" "haystack.items" "h\"" (repeated 65 "a") "хранилище" ];
  };
  # The value of an HTTP header: no control character and nothing beyond U+00FF, at most 128 characters.
  user = {
    admitted = [ "haystack" "haystack reader" "h" "!~" (repeated 128 "u") ];
    refused = [ "" "line\nbreak" "tab\tstop" (repeated 129 "u") "читатель" ];
    # Admitted by the server and not by the modules, whose pattern sees bytes and admits visible ASCII only.
    serverOnly = [ "müller" ];
  };
  startWaitMs = {
    admitted = [ 1000 120000 3600000 ];
    refused = [ 0 999 3600001 ];
  };
}
