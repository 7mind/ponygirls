# URLs of a ClickHouse endpoint by the server's verdict (haystack.Config: java.net.URI, the port's range, then
# ponygirls.clickhouse.Endpoint.validate). The modules' rule (nix/lib/service-clickhouse-options.nix, `url.admits`) is
# evaluated on each of them by the evaluation checks, and haystack-module-config gives each to the native
# check-config: a URL the two judge differently fails one of the checks. The password in a URL here is synthetic.
{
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
}
