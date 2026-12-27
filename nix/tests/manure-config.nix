# Native check-config parses config only; referenced secrets/roots/DB/models must
# not be opened. Special-file references make accidental IO fail boundedly.
# It also accepts what the Home Manager stack renders for an embedding endpoint of each kind (declared: the members of
# the embedding space; reported: manifestUrl in their place), as the files they are: none of the paths they name exists.
# And the block of provider sign-in as the stack renders it, in Manure's spelling of its members: accepted as that
# file, and refused, by the member's name, as a copy with one member wrong.
{ pkgs, manurePackage }:
let native=manurePackage.nativeArtifact;
  endpoint={operationUrl="http://127.0.0.1:8081/v1/embeddings";credentialFile="/run/secrets/embedding-key";deadlineMs=30000;maxResponseBytes=1048576;maxBatch=16;maxInputBytes=16384;maxRequestBytes=1048576;maxConcurrent=2;maxQueued=8;batchSize=4;leaseSeconds=120;pollIntervalMs=500;};
  kinds={
    declared=endpoint//{model="fixture-embedding";revision="fixture-v1";dimensions=384;sendDimensions=false;documentPrefix="passage: ";queryPrefix="query: ";normalization="cosine";};
    reported=endpoint//{manifestUrl="http://127.0.0.1:8081/v1/embeddings/manifest";};
  };
  # The stack's legacy binding, without flake inputs (every package of the fixtures is given).
  stack=manure: (pkgs.lib.evalModules {
    specialArgs={inherit pkgs;};
    modules=[(import ../hm/agentic-services-server.nix {inputs={};}) ./user-services-stub.nix ./agentic-services-legacy-config.nix {smind.hm.services.agentic.manure=manure;}];
  }).config.lib.ponygirls.agenticServices.manureConfig;
  rendered=embedding: stack {inherit embedding;};
  # Provider sign-in on: an issuer with a secret and trust anchors, an OAuth app, a rule, and a user with an identity.
  signInOn=stack {
    embedding=kinds.declared;
    users.alice={type="human";login="alice";passwordHashFile="/run/secrets/manure-alice.pbkdf2";identities=[{provider="github";subject="1234567";}];};
    accounts={enable=true;sso={enable=true;
      providers={
        corp.oidc={issuer="https://id.example.org";clientId="artifacts";clientSecretFile="/run/secrets/corp-secret";caFile="/run/secrets/corp-ca";};
        github={kind="github";github={clientId="0123456789abcdef0123";clientSecretFile="/run/secrets/github-secret";};};
      };
      rules=[{name="everyone";provider="corp";everyone=true;outcome="review";}];
    };};
  };
in pkgs.runCommand "manure-native-config-only-boundary" {
  nativeBuildInputs=[pkgs.python3];
} ''
  python3 - ${native}/libexec/manure-server ${signInOn} ${rendered kinds.declared} ${rendered kinds.reported} <<'PY'
  import copy,json,os,pathlib,subprocess,sys,tempfile
  artifact=pathlib.Path(sys.argv[1])
  with tempfile.TemporaryDirectory(prefix='manure-config-only-') as directory:
      root=pathlib.Path(directory);fifo=root/'must-not-open';os.mkfifo(fifo,0o600)
      control=root/'must-not-create-control';data=control/'data'
      config={'posix_library':None,'data_dir':str(data),'migration_receipt_dir':str(control),'api_origin':'http://127.0.0.1:12345','port':12345,'loopback_dev':True,'content_mode':'path',
          'database':{'jdbcUrl':'jdbc:postgresql://127.0.0.1:1/not-live','user':'manure','passwordFile':str(fifo),'limits':{'maxConnections':4,'maxQueued':16,'queueTimeoutMs':5000,'connectTimeoutMs':5000,'statementTimeoutMs':30000,'lockTimeoutMs':5000,'idleTransactionTimeoutMs':30000,'socketTimeoutMs':30000}},
          'users':[{'id':'fixture','type':'human','tokens':[{'id':'primary','hashFile':str(fifo)}]}],
          'embedding':{'operationUrl':'http://127.0.0.1:1/v1/embeddings','model':'fixture','revision':'immutable-fixture','dimensions':2,'sendDimensions':False,'documentPrefix':"",'queryPrefix':"",'normalization':'cosine','credentialFile':str(fifo),'deadlineMs':1000,'maxResponseBytes':65536,'maxBatch':1,'maxInputBytes':8192,'maxRequestBytes':65536,'maxConcurrent':1,'maxQueued':1,'batchSize':1,'leaseSeconds':30,'pollIntervalMs':1000}}
      path=root/'config.json'
      def invoke():
          path.write_text(json.dumps(config));return subprocess.run([str(artifact),'check-config',str(path)],capture_output=True,text=True,timeout=5)
      result=invoke();assert result.returncode==0 and result.stdout.strip()=='MANURE_CONFIG_OK'
      assert not data.exists() and not control.exists()
      config.update(loopback_dev=False,allow_insecure_http=True,allowed_api_origins=['http://localhost:12345'])
      assert invoke().returncode==0
      config['allowed_api_origins']=[config['api_origin']]
      assert invoke().returncode!=0
      config['allowed_api_origins']=['http://localhost:12345','http://localhost:12345']
      assert invoke().returncode!=0
  for rendered in sys.argv[3:]:
      result=subprocess.run([str(artifact),'check-config',rendered],capture_output=True,text=True,timeout=5)
      assert result.returncode==0 and result.stdout.strip()=='MANURE_CONFIG_OK',(rendered,result.stdout,result.stderr)
      print('check-config accepted the rendered embedding block of',sorted(json.loads(pathlib.Path(rendered).read_text())['embedding']))
  # Provider sign-in: the rendered file is accepted, and the block in it is judged, not passed over: a copy is accepted
  # again, and the copy with one member of Manure's spelling out of its range is refused by that member's name.
  def judged(path):
      result=subprocess.run([str(artifact),'check-config',str(path)],capture_output=True,text=True,timeout=5)
      return result.returncode,result.stdout+result.stderr
  status,said=judged(sys.argv[2]);assert status==0,(sys.argv[2],said)
  sound=json.loads(pathlib.Path(sys.argv[2]).read_text())
  with tempfile.TemporaryDirectory(prefix='manure-sign-in-') as directory:
      def copied(name,config):
          path=pathlib.Path(directory)/(name+'.json');path.write_text(json.dumps(config));return judged(path)
      status,said=copied('sound',sound);assert status==0,said
      for member,value in (('session_days',0),('password_form','absent')):
          wrong=copy.deepcopy(sound);assert member in wrong['accounts']['sso'],member
          wrong['accounts']['sso'][member]=value
          status,said=copied(member,wrong)
          assert status!=0 and f'accounts.sso.{member}:' in said,(member,status,said)
  print('check-config accepted the rendered block of provider sign-in and refused it with a wrong session_days and a wrong password_form')
  PY
  touch "$out"
''
