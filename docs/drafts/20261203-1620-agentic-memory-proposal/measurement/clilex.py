"""Shell-command lexer and classifier of CLI invocations of haystack / manure / chronicle.

classify(command_text) -> list of invocations, each a dict:
  service, binary ('path' = bare name on PATH, 'deployed-path', 'dev-path'), sub (first positional word),
  words (positional words), opts (option names), url ('' | 'loopback' | 'variable' | 'remote'), help (bool),
  env (names of environment assignments in front of the command), raw (the simple command, cut)
Rule for "real use of a deployed service" is in real_use(): the command word is the bare CLI name (resolved on PATH) or
the installed profile path; the URL (option or environment, shell variables of the same command resolved) is not a
loopback address or an unresolved variable; it is not a help or version request; the first positional word is a known
subcommand; no token or token file is supplied on the command (those are tests with other identities).
"""
import re, os
SERVICES = ('haystack', 'manure', 'chronicle')
SUBS = {
 'haystack': {'help','health','versions','whoami','get','search','history','put','edit','archive','unarchive','attention',
              'restore','pending','replay','reconcile','retrieve','analyze','complete','values','watch','login','logout',
              'status','account','token'},
 'manure': {'list','search','info','upload','fetch','delete','rotate-password','whoami'},
 'chronicle': {'versions','login','logout','settings','session-status','tokens','whoami','search','archive','session',
               'messages','chunks','passages','passage-spans','find','locate','context','raw','related','facets','tags',
               'activity','jobs','usage','collectors','progress','reindex','retry-failed','receipt','purge','groups',
               'ingest','report-progress','rpc','call'},
}
# options that take a value (so the value is not read as the subcommand)
VALUE_OPTS = {
 'haystack': {'color','url','auth','token-file','state-dir','timeout-ms','max-response-bytes','revision','expected-revision',
              'request-id','file','project','limit','cursor','sort','direction','caret','mode','offset','duration-ms',
              'max-events','password-file','name','secret-file','status'},
 'manure': {'color','cache-dir','limit','cursor','visibility','state','name','tag','hostname','project-path','access',
            'expires-in','resume','password','password-file'},
 'chronicle': {'url','auth','token-file','state-dir','timeout-ms','mode','project','branch','after','before','tag','session',
               'producer-session','offset','limit','cursor','revision','generation','sort','scope','collector','file',
               'message','start','end','before-bytes','after-bytes','output','login','password-file','name','scopes',
               'secret-out','target-profile','selection-hash','format','color'},
}
WRAPPERS = {'time','exec','command','nohup','sudo','env','stdbuf','nice','ionice','setsid','builtin','then','do','else','if','!','{','while','until'}

def lex(s):
    """Split shell text into simple commands (lists of words). Quotes are honoured; $( and ` open a new command;
    heredoc bodies are skipped."""
    cmds, cur, tok = [], [], None
    i, n = 0, len(s)
    heredocs = []
    def endtok():
        nonlocal tok
        if tok is not None:
            cur.append(tok); tok = None
    def endcmd():
        nonlocal cur
        endtok()
        if cur: cmds.append(cur)
        cur = []
    while i < n:
        c = s[i]
        if c == '\\' and i + 1 < n:
            if s[i+1] == '\n': i += 2; continue
            tok = (tok or '') + s[i+1]; i += 2; continue
        if c == "'":
            j = s.find("'", i + 1)
            if j < 0: j = n
            tok = (tok or '') + s[i+1:j]; i = j + 1; continue
        if c == '"':
            j = i + 1; buf = ''
            while j < n and s[j] != '"':
                if s[j] == '\\' and j + 1 < n: buf += s[j+1]; j += 2; continue
                if s[j] == '$' and j + 1 < n and s[j+1] == '(':
                    # command substitution inside double quotes: lex it as its own command(s)
                    depth, k = 1, j + 2
                    while k < n and depth:
                        if s[k] == '(': depth += 1
                        elif s[k] == ')': depth -= 1
                        k += 1
                    cmds.extend(lex(s[j+2:k-1])); buf += '$(…)'; j = k; continue
                buf += s[j]; j += 1
            tok = (tok or '') + buf; i = j + 1; continue
        if c == '$' and i + 1 < n and s[i+1] == '(':
            depth, k = 1, i + 2
            while k < n and depth:
                if s[k] == '(': depth += 1
                elif s[k] == ')': depth -= 1
                k += 1
            cmds.extend(lex(s[i+2:k-1])); tok = (tok or '') + '$(…)'; i = k; continue
        if c == '`':
            j = s.find('`', i + 1)
            if j < 0: j = n
            cmds.extend(lex(s[i+1:j])); tok = (tok or '') + '$(…)'; i = j + 1; continue
        if c == '<' and s.startswith('<<', i) and not s.startswith('<<<', i):
            m = re.match(r'<<-?\s*(["\']?)([A-Za-z_][\w]*)\1', s[i:])
            if m:
                heredocs.append(m.group(2)); i += m.end(); continue
        if c == '\n':
            endcmd(); i += 1
            while heredocs:
                word = heredocs.pop(0)
                m = re.compile(r'^[ \t]*' + re.escape(word) + r'[ \t]*$', re.M).search(s, i)
                i = m.end() + 1 if m else n
            continue
        if c in ';&|()':
            endcmd(); i += 1; continue
        if c == '#' and tok is None:
            j = s.find('\n', i)
            i = n if j < 0 else j
            continue
        if c in ' \t':
            endtok(); i += 1; continue
        if c in '<>':
            # redirection: drop operator and target
            if tok is not None and tok.isdigit(): tok = None   # file-descriptor number of the redirection
            endtok()
            m = re.match(r'[<>]+&?\s*', s[i:]); i += m.end()
            m = re.match(r'[^\s;&|()]+', s[i:])
            if m: i += m.end()
            continue
        tok = (tok or '') + c; i += 1
    endcmd()
    return cmds

ASSIGN = re.compile(r'^[A-Za-z_][A-Za-z0-9_]*=')
LOOP = re.compile(r'localhost|127\.0\.0\.1|\[::1\]|0\.0\.0\.0')
def url_kind(v, shellvars=None):
    if v is None: return ''
    for _ in range(3):   # resolve variables assigned earlier in the same shell text
        m = re.search(r'\$\{?([A-Za-z_][A-Za-z0-9_]*)\}?', v)
        if not m or not shellvars or m.group(1) not in shellvars: break
        v = v[:m.start()] + shellvars[m.group(1)] + v[m.end():]
    if LOOP.search(v): return 'loopback'
    if '$' in v: return 'variable'
    return 'remote'

def classify(text):
    out = []
    exported = {}  # NAME -> value, exported earlier in the same shell text
    shellvars = {}  # NAME -> value, plain assignments earlier in the same shell text
    for words in lex(text):
        w = list(words)
        if w and w[0] == 'export':
            for x in w[1:]:
                if ASSIGN.match(x):
                    k, v = x.split('=', 1); exported[k] = v; shellvars[k] = v
            continue
        if w and all(ASSIGN.match(x) for x in w):
            for x in w:
                k, v = x.split('=', 1); shellvars[k] = v
            continue
        env = dict(exported)
        progressed = True
        while w and progressed:
            progressed = False
            if ASSIGN.match(w[0]):
                k, v = w[0].split('=', 1); env[k] = v; w = w[1:]; progressed = True
            elif w[0] == 'command' and len(w) > 1 and w[1] in ('-v', '-V'):
                w = []   # a lookup of the command, not an invocation
            elif w[0] in WRAPPERS:
                isenv = w[0] == 'env'
                w = w[1:]; progressed = True
                while w and w[0].startswith('-') and w[0] != '--':
                    w = w[2:] if (isenv and w[0] in ('-u', '--unset', '-C', '--chdir')) else w[1:]
            elif w[0] == 'timeout':
                w = w[1:]
                while w and w[0].startswith('-'):
                    w = w[2:] if w[0] in ('-k', '-s', '--signal', '--kill-after') else w[1:]
                w = w[1:]; progressed = True
            elif len(w) == 1 and w[0] == '$(…)':
                break
        if not w: continue
        base = os.path.basename(w[0])
        if base.endswith('-run'): base = base[:-4]
        if base not in SERVICES: continue
        svc = base
        cmdword = w[0]
        if '/' not in cmdword: binary = 'path'
        elif re.match(r'^(/home/[^/]+/\.nix-profile|/etc/profiles/per-user/[^/]+|/run/current-system/sw|~/\.nix-profile)/bin/', cmdword): binary = 'deployed-path'
        else: binary = 'dev-path'
        pos, opts, url, help_, optvals = [], [], None, False, {}
        j = 1
        while j < len(w):
            a = w[j]
            if a == '--': pos.extend(w[j+1:]); break
            if a.startswith('--'):
                name, _, val = a[2:].partition('=')
                opts.append(name)
                if name in ('help', 'version'): help_ = True
                if name in VALUE_OPTS[svc] and '=' not in a:
                    val = w[j+1] if j + 1 < len(w) else ''; j += 1
                optvals.setdefault(name, []).append(val)
                if name == 'url': url = val
            elif a.startswith('-') and len(a) > 1:
                opts.append(a)
                if a in ('-h', '-V'): help_ = True
            else:
                pos.append(a)
            j += 1
        sub = pos[0] if pos else ''
        if sub == 'help' or (svc == 'chronicle' and sub in ('rpc', 'call') and len(pos) > 1 and pos[1] == 'help'): help_ = True
        up = svc.upper() + '_URL'
        if url is None and up in env: url = env[up]
        out.append({'service': svc, 'binary': binary, 'sub': sub, 'words': pos, 'opts': opts, 'optvals': optvals, 'url': url_kind(url, shellvars), 'help': help_,
                    'env': sorted(k for k in env if k.startswith(svc.upper() + '_')), 'raw': ' '.join(w)[:400], 'cmdword': cmdword})
    return out

def real_use(inv):
    """Verdict for one invocation: 'real', or the noise reason."""
    if inv['binary'] == 'dev-path': return 'dev-binary'
    if inv['url'] == 'loopback': return 'local-or-test-server'
    if inv['url'] == 'variable': return 'url-in-unresolved-variable'
    if inv['help'] or not inv['sub']: return 'help-or-version'
    if inv['sub'] not in SUBS[inv['service']]: return 'not-a-subcommand'
    if any(e.endswith(('_TOKEN_FILE', '_TOKEN', '_URL_FILE')) for e in inv['env']) or 'token-file' in inv['opts']:
        return 'explicit-credentials'
    return 'real'
