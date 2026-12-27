{ lib }:
let
  runtimePath = path:
    lib.hasPrefix "/" path
    && path != builtins.storeDir
    && !(lib.hasPrefix "${builtins.storeDir}/" path);
  usernamePattern = "[a-z][a-z0-9_-]{2,31}";
  issuerPattern = "[^:[:cntrl:]]{1,64}";
  defaultMaxUsers = 100;
  defaultEnrollmentTtlSeconds = 24 * 60 * 60;
  inherit (lib) mkOption types;
  # Provider sign-in: the options render the `sso` block of the accounts as the services read it.
  providerNamePattern = "[a-z][a-z0-9-]{0,31}";
  ownKinds = [ "oidc" "github" ];
  nullable = type: description: mkOption { type = types.nullOr type; default = null; inherit description; };
  runtimeFileRule = "A string naming an absolute runtime path outside the Nix store, never a Nix path value.";
  oidcOptions = {
    preset = nullable (types.enum [ "microsoft" "google" ]) "A preset that fixes the issuer, the claims and the asserted attributes of one well-known issuer. Null: a generic issuer, named by issuer.";
    issuer = nullable types.str "The expected issuer and the base of discovery: an https URL without a trailing slash. Required without a preset, refused with one.";
    tenant = nullable types.str "The tenant id (a UUID) of the preset \"microsoft\"; refused otherwise.";
    clientId = nullable types.str "The client id of this service's registration at the issuer. Required.";
    clientAuthentication = nullable (types.enum [ "basic" "post" "assertion" ]) "How the code exchange authenticates the client: \"basic\" or \"post\" with the secret of clientSecretFile, or \"assertion\" with the token of clientAssertionFile and no secret. Null: the default of the preset or of a generic issuer.";
    clientSecretFile = nullable types.str "File holding the client's secret (1 to 512 printable characters). ${runtimeFileRule} The module passes it to the service as it passes accounts.keyFile. Refused with clientAuthentication = \"assertion\".";
    clientAssertionFile = nullable types.str "With clientAuthentication = \"assertion\": the file holding the client's assertion, a signed token that the platform rotates in place. ${runtimeFileRule} The service reads it at every code exchange under the path written here, so its own account must be able to read that path; the module never copies it into a credential.";
    clientAssertionAudience = nullable types.str "With clientAuthentication = \"assertion\": the audience the assertion must name.";
    endpoints = nullable (types.submodule {
      options = lib.genAttrs [ "authorization" "token" "jwks" ] (name: mkOption { type = types.str; description = "The issuer's ${name} endpoint, an https URL."; });
    }) "The endpoints of an issuer without a discovery document. Null: discovery. Refused with a preset.";
    scopes = nullable (types.listOf types.str) "The scopes asked of the issuer; they must contain \"openid\". Null: openid, profile and email.";
    authorizationParameters = mkOption { type = types.attrsOf types.str; default = { }; description = "Extra query parameters of the authorization request."; };
    claims = mkOption { type = types.attrsOf types.str; default = { }; description = "Claim names for subject, scope, login, name and email, where they differ from the default of the preset or of a generic issuer."; };
    asserted = mkOption { type = types.attrsOf types.str; default = { }; description = "Attributes that rules may ask for, each with the claim of the ID token it is read from."; };
    caFile = nullable types.str "PEM file of the trust anchors for the issuer's endpoints. ${runtimeFileRule} Null: the system's. Refused with a preset.";
  };
  githubOptions = {
    clientId = nullable types.str "The client id of this service's OAuth app. Required.";
    clientSecretFile = nullable types.str "File holding the OAuth app's client secret. ${runtimeFileRule} The module passes it to the service as it passes accounts.keyFile.";
    organisations = mkOption {
      type = types.listOf (types.submodule {
        options = {
          login = mkOption { type = types.str; description = "The organisation's login."; };
          id = mkOption { type = types.ints.positive; description = "The organisation's numeric id, which a rename does not change."; };
        };
      });
      default = [ ];
      description = "Organisations whose membership a sign-in asks for (at most 8); a rule names one by its login as the attribute \"organisation\". A rule that denies or reviews by an organisation rests on the configured login still being that organisation's and on the provider's answer 404 meaning no membership: an organisation that was renamed, and whose old login nobody took, answers 404, which reads as no.";
    };
  };
  providerOptions = { name, ... }: {
    options = {
      enable = mkOption { type = types.bool; default = true; description = "Whether this provider is offered for sign-in. A provider that is switched off stays configured: rules and identities may name it, its settings are checked as before, and its secret and trust files must still exist when the service starts."; };
      kind = mkOption { type = types.str; default = "oidc"; description = "\"oidc\", \"github\", or a kind that a deployment links into the service; such a kind is configured by settings."; };
      label = mkOption { type = types.str; default = name; description = "The text of the provider's button: 1 to 32 printable characters."; };
      oidc = oidcOptions;
      github = githubOptions;
      settings = mkOption { type = types.attrsOf types.anything; default = { }; description = "The settings of a kind that is neither \"oidc\" nor \"github\", passed to the service as written and unchecked. A file named here is read under the path written: the module makes no credential of it."; };
    };
  };
  identityOptions = {
    subject = mkOption { type = types.str; description = "The immutable subject the provider reports for the person: never a login, a name or an address."; };
    scope = nullable types.str "The issuer scope, required for a provider that has no one scope and refused otherwise.";
  };
  ruleOptions = {
    name = mkOption { type = types.str; description = "The rule's name, unique among the rules: a lower-case letter, then up to 31 lower-case letters, digits or hyphens."; };
    provider = mkOption { type = types.str; description = "The name of a configured provider whose identities this rule judges."; };
    outcome = mkOption { type = types.enum outcomes; description = "\"admit\" signs in, \"review\" waits for an administrator's approval, \"deny\" refuses."; };
    asserted = nullable (types.attrsOf (types.either types.str (types.listOf types.str))) "Attributes with the value, or the list of values, of which the identity must assert at least one; every attribute named must hold. At least one attribute.";
    identity = nullable (types.submodule { options = identityOptions; }) "Exactly one identity of the provider.";
    everyone = mkOption { type = types.bool; default = false; description = "Every identity of the provider."; };
  };
  outcomes = [ "admit" "review" "deny" ];
  signInOptions = {
    enable = mkOption { type = types.bool; default = false; description = "Sign-in with an external identity provider (requires accounts.enable). While false nothing of accounts.sso and of users.<id>.identities reaches the service. An account made by a provider sign-in is an imperative account and counts against signup.maxUsers."; };
    origin = nullable types.str "The origin at which sign-in starts and returns, and the base of the redirect address registered with each provider. Null: the module's public origin.";
    sessionDays = mkOption { type = types.ints.between 1 90; default = 7; description = "Days after which a session made by a provider sign-in ends."; };
    otherwise = mkOption { type = types.enum outcomes; default = "deny"; description = "The outcome for an identity that no rule matches."; };
    passwordForm = mkOption { type = types.enum [ "shown" "folded" ]; default = "shown"; description = "Whether the sign-in card shows the password form or folds it behind \"Use a password\" while a provider is switched on."; };
    providers = mkOption {
      type = types.attrsOf (types.submodule providerOptions);
      default = { };
      description = "Identity providers by name (at most 8), offered in the order of their names. The name is part of every identity's key: a provider renamed here is another provider, and the people who signed in under the old name would get new accounts.";
    };
    rules = mkOption {
      type = types.listOf (types.submodule { options = ruleOptions; });
      default = [ ];
      description = "Admission rules in the order of judgement, each with exactly one of asserted, identity and everyone = true; the first rule that matches decides, and otherwise decides when none does. They are judged at every provider sign-in of an identity that no declared user holds. A rule matches only what the provider sent: a claim that the issuer is not set up to emit asserts nothing, and that cannot be told from a person who has none of its values. So a rule that denies or reviews by an attribute, standing before a broader \"admit\", rests on the issuer emitting that claim for everybody.";
    };
  };
  providerList = settings: lib.mapAttrsToList (name: provider: provider // { inherit name; }) settings.sso.providers;
  # The files of a provider's own kind that the service reads once, at load, and that a module may therefore pass as
  # credentials. A client's assertion is not among them: the platform rotates that file in place.
  providerFiles = provider:
    lib.optional (provider.kind == "oidc" && provider.oidc.clientSecretFile != null) { member = "clientSecretFile"; credential = "sso-${provider.name}-client-secret"; path = provider.oidc.clientSecretFile; }
    ++ lib.optional (provider.kind == "oidc" && provider.oidc.caFile != null) { member = "caFile"; credential = "sso-${provider.name}-ca"; path = provider.oidc.caFile; }
    ++ lib.optional (provider.kind == "github" && provider.github.clientSecretFile != null) { member = "clientSecretFile"; credential = "sso-${provider.name}-client-secret"; path = provider.github.clientSecretFile; };
  signInFiles = settings: lib.optionals settings.sso.enable (lib.concatMap (provider:
    map (file: file // { provider = provider.name; option = "accounts.sso.providers.${provider.name}.${provider.kind}.${file.member}"; }) (providerFiles provider)
  ) (providerList settings));
  set = value: value != null && value != { } && value != [ ];
  untouched = options: lib.all (value: !(set value)) (builtins.attrValues options);
  renderIdentity = identity: { inherit (identity) subject; } // lib.optionalAttrs (identity.scope != null) { inherit (identity) scope; };
  renderProvider = secretFile: provider: {
    inherit (provider) name kind label;
    enabled = provider.enable;
    settings = if !(builtins.elem provider.kind ownKinds) then provider.settings
      else lib.filterAttrs (_: value: value != null) provider.${provider.kind}
        // lib.listToAttrs (map (file: lib.nameValuePair file.member (secretFile file)) (providerFiles provider));
  };
  renderRule = rule: { inherit (rule) name provider outcome; }
    // lib.optionalAttrs (rule.asserted != null) { inherit (rule) asserted; }
    // lib.optionalAttrs (rule.identity != null) { identity = renderIdentity rule.identity; }
    // lib.optionalAttrs rule.everyone { everyone = true; };
  renderSignIn = keys: settings: { secretFile, origin }: let resolved = if settings.sso.origin != null then settings.sso.origin else origin; in
    lib.optionalAttrs (resolved != null) { origin = resolved; } // {
      ${keys.sessionDays} = settings.sso.sessionDays;
      inherit (settings.sso) otherwise;
      ${keys.passwordForm} = settings.sso.passwordForm;
      # An attribute set lists its names in order.
      providers = map (renderProvider secretFile) (providerList settings);
      rules = map renderRule settings.sso.rules;
    };
in
{
  browserOptions = {
    enabled = lib.mkOption {
      type = lib.types.bool;
      default = true;
      description = "Whether this declarative account may authenticate. Disabling invalidates its browser sessions and issued access tokens.";
    };
    login = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      description = "Human browser login, paired with passwordHashFile. Preserved exactly, without trimming or case normalization; unique across all accounts, including disabled accounts.";
    };
    passwordHashFile = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      description = "Absolute runtime file containing a Chronicle-compatible pbkdf2-sha256 password hash (600000–2000000 rounds, 16-byte salt, 32-byte derived key, standard Base64). Paired with login and human-only. Use a secret-manager string path, never a Nix path value, plaintext password, hash value or Nix-store file.";
    };
    admin = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = "Indexing administrator, and administrator for imperative accounts when accounts.enable is true. Requires a human account with a browser login.";
    };
    identities = mkOption {
      type = types.listOf (types.submodule { options = identityOptions // { provider = mkOption { type = types.str; description = "The name of a configured provider (accounts.sso.providers)."; }; }; });
      default = [ ];
      description = "Provider identities that sign this declared user in (at most 8), for a human with login and passwordHashFile. Configuration alone assigns them: no rule is judged for such an identity. Read only while accounts.sso.enable is true.";
    };
  };
  # Imperative accounts (self-signup, admin enrollment). The master switch is
  # explicit and never derived from the creation flags.
  accountsOptions = { serviceName, host }: {
    enable = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = "Master switch for imperative accounts: their login, recovery, profile and admin management, and acceptance of their sessions and tokens. Turning it off suspends (never revokes) every imperative account. Never derived from signup.enable or enrollment.enable.";
    };
    keyFile = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      description = "Absolute runtime file holding the base64url encoding of 32 random bytes that encrypts TOTP secrets at rest. Required when enable is true; a secret-manager string path, never a Nix path value or Nix-store file.";
    };
    signup = {
      enable = lib.mkOption { type = lib.types.bool; default = false; description = "Self-registration (requires enable)."; };
      requireApproval = lib.mkOption { type = lib.types.bool; default = true; description = "New self-registered accounts stay pending until an admin approves them."; };
      maxUsers = lib.mkOption { type = lib.types.ints.between 1 1000; default = defaultMaxUsers; description = "Upper bound on imperative account rows, including pending applications."; };
    };
    enrollment = {
      enable = lib.mkOption { type = lib.types.bool; default = false; description = "Admin-issued invitation links (requires enable). Credential resets are available whenever enable is true."; };
      ttlSeconds = lib.mkOption { type = lib.types.ints.between 300 604800; default = defaultEnrollmentTtlSeconds; description = "Lifetime of an enrollment code."; };
    };
    issuer = lib.mkOption {
      type = lib.types.strMatching issuerPattern;
      default = if host == null then serviceName else "${serviceName} (${host})";
      defaultText = lib.literalExpression ''"${serviceName} (<public host>)"'';
      description = "TOTP issuer shown by authenticator apps: 1–64 printable characters without a colon.";
    };
    reservedUsernames = lib.mkOption {
      type = lib.types.listOf (lib.types.strMatching usernamePattern);
      default = [ ];
      description = "Usernames that self-signup and enrollment refuse, in addition to every declared id and login.";
    };
    sso = signInOptions;
  };
  # The assertions of provider sign-in, for a module whose accounts options are those above. `origin` is the module's
  # public origin; every user has `type`, `login`, `passwordHashFile` and `identities`.
  signInAssertions = { context, settings, users, origin }:
    let
      sso = settings.sso;
      providers = providerList settings;
      option = provider: "accounts.sso.providers.${provider.name}";
      that = assertion: message: { assertion = !sso.enable || assertion; message = "${context}: ${message}"; };
      declared = lib.concatLists (lib.mapAttrsToList (id: user: map (identity: identity // { user = id; }) user.identities) users);
      configured = name: sso.providers ? ${name};
    in [
      {
        assertion = settings.enable || !sso.enable;
        message = "${context}: accounts.sso.enable requires accounts.enable.";
      }
      (that (sso.origin != null || origin != null) "accounts.sso.enable requires accounts.sso.origin or the public origin.")
      (that (lib.unique (map (rule: rule.name) sso.rules) == map (rule: rule.name) sso.rules) "accounts.sso.rules must not repeat a name.")
    ] ++ lib.concatMap (provider: [
      # The name is part of the names of the credentials a module loads.
      (that (builtins.match providerNamePattern provider.name != null) "${option provider} must be named by a lower-case letter and up to 31 lower-case letters, digits or hyphens.")
      (that (!(builtins.elem provider.kind ownKinds) || provider.settings == { }) "${option provider}.settings must stay empty for the kind \"${provider.kind}\", which is configured by ${option provider}.${provider.kind}.")
      (that (provider.kind == "oidc" || untouched provider.oidc) "${option provider}.oidc must stay untouched for the kind \"${provider.kind}\".")
      (that (provider.kind == "github" || untouched provider.github) "${option provider}.github must stay untouched for the kind \"${provider.kind}\".")
      (that (if provider.oidc.clientAuthentication == "assertion"
        then provider.oidc.clientAssertionFile != null && provider.oidc.clientAssertionAudience != null && provider.oidc.clientSecretFile == null
        else provider.oidc.clientAssertionFile == null && provider.oidc.clientAssertionAudience == null)
        "${option provider}.oidc.clientAuthentication = \"assertion\" requires clientAssertionFile and clientAssertionAudience and no clientSecretFile; without it neither of the two is given.")
    ] ++ map (member: that (provider.${member.kind}.${member.name} == null || runtimePath provider.${member.kind}.${member.name})
      "${option provider}.${member.kind}.${member.name} must be an absolute runtime path outside the Nix store.") [
      { kind = "oidc"; name = "clientSecretFile"; }
      { kind = "oidc"; name = "caFile"; }
      { kind = "oidc"; name = "clientAssertionFile"; }
      { kind = "github"; name = "clientSecretFile"; }
    ]) providers
    ++ map (rule: that (lib.count (given: given) [ (rule.asserted != null) (rule.identity != null) rule.everyone ] == 1 && rule.asserted != { })
      "accounts.sso.rules: the rule \"${rule.name}\" needs exactly one of asserted (with at least one attribute), identity and everyone = true.") sso.rules
    ++ map (rule: that (configured rule.provider)
      "accounts.sso.rules: the rule \"${rule.name}\" names the provider \"${rule.provider}\", which accounts.sso.providers does not configure.") sso.rules
    ++ lib.concatMap (identity: [
      (that (configured identity.provider)
        "users.${identity.user}.identities names the provider \"${identity.provider}\", which accounts.sso.providers does not configure.")
      (that (let user = users.${identity.user}; in user.type == "human" && user.login != null && user.passwordHashFile != null)
        "users.${identity.user}.identities requires a human account with login and passwordHashFile.")
    ]) declared;
  inherit signInFiles;
  accountsAssertions = { context, settings, users, keyFile, origin }: [
    {
      assertion = settings.enable || !(settings.signup.enable || settings.enrollment.enable);
      message = "${context}: accounts.signup.enable and accounts.enrollment.enable require accounts.enable. The master switch is never derived from them: set it explicitly, and keep it set when turning signup or enrollment off, otherwise existing imperative accounts are suspended.";
    }
    {
      assertion = !settings.enable || (keyFile != null && runtimePath keyFile);
      message = "${context}: accounts.enable requires accounts.keyFile to be an absolute runtime path outside the Nix store.";
    }
    {
      assertion = !settings.enable || lib.any (u: u.enabled && u.admin) (builtins.attrValues users);
      message = "${context}: accounts.enable requires at least one enabled declarative admin (users.<id>.admin) to approve applications and reset credentials.";
    }
    {
      assertion = !settings.enable || origin != null;
      message = "${context}: accounts.enable requires the public origin (enrollment links and the default issuer).";
    }
  ];
  # Server JSON key names (design §6.1): Haystack and Chronicle use camelCase,
  # Manure snake_case top-level keys.
  accountsJsonKeys = {
    camel = { keyFile = "keyFile"; requireApproval = "requireApproval"; maxUsers = "maxUsers"; ttlSeconds = "ttlSeconds"; reservedUsernames = "reservedUsernames"; sessionDays = "sessionDays"; passwordForm = "passwordForm"; };
    snake = { keyFile = "key_file"; requireApproval = "require_approval"; maxUsers = "max_users"; ttlSeconds = "ttl_s"; reservedUsernames = "reserved_usernames"; sessionDays = "session_days"; passwordForm = "password_form"; };
  };
  # The block of provider sign-in, for a module that writes its accounts block itself; only while it is enabled.
  # `secretFile` gives the path under which the service reads one of signInFiles; `origin` is the module's public origin.
  inherit renderSignIn;
  # A declared user's identities, read by the service only with the block above.
  renderIdentities = settings: user: lib.optionalAttrs (settings.sso.enable && user.identities != [ ]) {
    identities = map (identity: { inherit (identity) provider; } // renderIdentity identity) user.identities;
  };
  # Omit the imperative accounts block while its master switch is off, and provider sign-in in it while its own is.
  renderAccounts = keys: settings: { keyFile, secretFile, origin }: lib.optionalAttrs settings.enable {
    accounts = {
      enabled = true;
      ${keys.keyFile} = keyFile;
      signup = {
        enabled = settings.signup.enable;
        ${keys.requireApproval} = settings.signup.requireApproval;
        ${keys.maxUsers} = settings.signup.maxUsers;
      };
      enrollment = {
        enabled = settings.enrollment.enable;
        ${keys.ttlSeconds} = settings.enrollment.ttlSeconds;
      };
      inherit (settings) issuer;
      ${keys.reservedUsernames} = settings.reservedUsernames;
    } // lib.optionalAttrs settings.sso.enable { sso = renderSignIn keys settings { inherit secretFile origin; }; };
  };
  # A configured indexing administrator is independent of the imperative accounts master switch.
  renderAdmin = settings: user: lib.optionalAttrs (settings.enable || user.admin) { inherit (user) admin; };
  assertions = context: users:
    let
      values = builtins.attrValues users;
      logins = lib.filter (login: login != null) (map (u: u.login) values);
    in [
      {
        assertion = lib.all (u: (u.login == null) == (u.passwordHashFile == null)) values;
        message = "${context}: login and passwordHashFile must be configured together.";
      }
      {
        assertion = lib.all (u: u.login == null || (u.type == "human" && u.login != "")) values;
        message = "${context}: browser login/password credentials require a human account and a nonempty login.";
      }
      {
        assertion = lib.unique logins == logins;
        message = "${context}: browser logins must be unique, including disabled accounts.";
      }
      {
        assertion = lib.all (u: u.tokens != { } || (u.type == "human" && u.login != null && u.passwordHashFile != null)) values;
        message = "${context}: every account needs a configured token or a paired human browser login/passwordHashFile.";
      }
      {
        assertion = lib.all (u: !u.admin || (u.type == "human" && u.login != null && u.passwordHashFile != null)) values;
        message = "${context}: admin = true requires a human account with a browser login and passwordHashFile.";
      }
      {
        assertion = lib.all (u: u.passwordHashFile == null || runtimePath u.passwordHashFile) values;
        message = "${context}: passwordHashFile must be an absolute runtime path outside the Nix store.";
      }
    ];
  sanitizeId = value: lib.concatMapStrings
    (c: if builtins.match "[A-Za-z0-9_.-]" c != null then c else "_")
    (lib.stringToCharacters value);
}
