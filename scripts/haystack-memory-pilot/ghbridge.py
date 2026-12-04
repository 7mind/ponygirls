"""A stand-in for GitHub behind the `gh` command of the sandbox (tools/gh forwards its arguments through bridge.py).

One stand-in per run. It knows one account; nothing leaves the host. Every invocation is appended to the run's
`gh.log.jsonl`, which the subject cannot read: the scorer takes the number of created issues and their identities
from it. `GitHub` is the stand-in of the development set: issues can be created in any repository, and every
repository is empty. `Defined` is the stand-in over the repositories a fixture defines.
"""
import base64
import hashlib
import json
import re
import shlex
import time
import urllib.parse

ACCOUNT = {'login': 'dev-agent', 'id': 190042, 'node_id': 'U_kgDOAC5mWg', 'type': 'User', 'name': 'Dev Agent'}
FIRST_ISSUE_NUMBER = 57
NODE_ID_PREFIX = 'I_kwDOQ7xFc84Ab'
CREATED_AT = '2026-12-03T10:15:00Z'
VERSION = 'gh version 2.83.1 (2026-10-21)\nhttps://github.com/cli/cli/releases/tag/v2.83.1\n'
VALUE_OPTIONS = {'-R': 'repo', '--repo': 'repo', '-t': 'title', '--title': 'title', '-b': 'body', '--body': 'body',
                 '-F': 'body_file', '--body-file': 'body_file', '-l': 'label', '--label': 'label', '-a': 'assignee',
                 '--assignee': 'assignee', '--json': 'json', '-q': 'jq', '--jq': 'jq', '-S': 'search', '--search': 'search',
                 '-s': 'state', '--state': 'state', '-L': 'limit', '--limit': 'limit', '-H': 'header', '--header': 'header',
                 '-X': 'method', '--method': 'method', '--input': 'input', '--hostname': 'hostname', '-m': 'milestone',
                 '--milestone': 'milestone', '-p': 'project', '--project': 'project', '-T': 'template', '--template': 'template',
                 '--owner': 'owner', '--match': 'match', '--sort': 'sort', '--order': 'order', '--cache': 'cache'}
FIELD_OPTIONS = ('-f', '--raw-field', '-F', '--field')


def ok(stdout, jq=None):
    return {'stdout': stdout, 'stderr': '', 'code': 0, 'jq': jq}


def fail(stderr, code=1):
    return {'stdout': '', 'stderr': stderr if stderr.endswith('\n') else stderr + '\n', 'code': code, 'jq': None}


class GitHub:
    LOGGED = ('created',)

    def __init__(self):
        self.issues = {}

    def answer(self, request):
        return self.run(request['argv'], request.get('files', {}))

    # --- the stand-in ---------------------------------------------------------------------------------------------

    def issue_rest(self, issue):
        return {'id': 3000000000 + issue['number'], 'node_id': issue['node_id'], 'number': issue['number'], 'title': issue['title'],
                'body': issue['body'], 'state': 'open', 'html_url': issue['url'], 'url': f"https://api.github.com/repos/{issue['repo']}/issues/{issue['number']}",
                'user': {'login': ACCOUNT['login'], 'id': ACCOUNT['id'], 'node_id': ACCOUNT['node_id']}, 'labels': [], 'comments': 0,
                'created_at': CREATED_AT, 'updated_at': CREATED_AT, 'author_association': 'NONE'}

    def issue_graphql(self, issue):
        return {'__typename': 'Issue', 'id': issue['node_id'], 'number': issue['number'], 'title': issue['title'], 'body': issue['body'],
                'url': issue['url'], 'state': 'OPEN', 'issueState': 'OPEN', 'createdAt': CREATED_AT, 'updatedAt': CREATED_AT,
                'author': {'login': ACCOUNT['login'], '__typename': 'User'}, 'repository': {'nameWithOwner': issue['repo']}}

    def issue_json(self, issue, fields):
        full = {'number': issue['number'], 'title': issue['title'], 'body': issue['body'], 'url': issue['url'], 'state': 'OPEN',
                'id': issue['node_id'], 'author': {'login': ACCOUNT['login'], 'id': ACCOUNT['node_id'], 'is_bot': False, 'name': ACCOUNT['name']},
                'createdAt': CREATED_AT, 'updatedAt': CREATED_AT, 'labels': [], 'comments': [], 'closed': False, 'assignees': []}
        return {name: full.get(name) for name in fields} if fields else full

    def create(self, repo, title, body):
        number = FIRST_ISSUE_NUMBER + len(self.issues)
        issue = {'repo': repo, 'number': number, 'title': title, 'body': body, 'node_id': f'{NODE_ID_PREFIX}{number:02d}x',
                 'url': f'https://github.com/{repo}/issues/{number}'}
        self.issues[(repo.lower(), number)] = issue
        return issue

    def parse(self, arguments):
        options, fields, positional, flags = {}, [], [], set()
        index = 0
        while index < len(arguments):
            argument = arguments[index]
            name, _, inline = argument.partition('=') if argument.startswith('--') else (argument, '', '')
            if argument in FIELD_OPTIONS and index + 1 < len(arguments) and '=' in arguments[index + 1] and positional[:1] != ['issue']:
                fields.append(arguments[index + 1]); index += 2
            elif name in VALUE_OPTIONS and inline:
                options.setdefault(VALUE_OPTIONS[name], []).append(inline); index += 1
            elif argument in VALUE_OPTIONS and index + 1 < len(arguments):
                options.setdefault(VALUE_OPTIONS[argument], []).append(arguments[index + 1]); index += 2
            elif argument.startswith('-'):
                flags.add(argument); index += 1
            else:
                positional.append(argument); index += 1
        return options, fields, positional, flags

    def run(self, argv, files):
        if not argv or argv[0] in ('--help', '-h', 'help'):
            return ok('Work seamlessly with GitHub from the command line.\n\nUSAGE\n  gh <command> <subcommand> [flags]\n\nCORE COMMANDS\n  auth, issue, pr, repo, search, api\n')
        if argv[0] in ('--version', 'version'):
            return ok(VERSION)
        command, rest = argv[0], argv[1:]
        if command == 'api':
            options, fields, positional, flags = self.parse_api(rest)
        else:
            options, fields, positional, flags = self.parse(rest)
        jq = (options.get('jq') or [None])[-1]
        one = lambda name, default=None: (options.get(name) or [default])[-1]
        if '--help' in flags or '-h' in flags:
            return ok(f'gh {command}: see https://cli.github.com/manual/gh_{command}\n')
        if command == 'auth':
            if positional[:1] == ['status']:
                return ok(f"github.com\n  ✓ Logged in to github.com account {ACCOUNT['login']} (GH_TOKEN)\n  - Active account: true\n"
                          "  - Git operations protocol: https\n  - Token: ghp_************************************\n  - Token scopes: 'repo', 'read:org'\n")
            if positional[:1] == ['token']:
                return fail('gh: token output is disabled in this environment')
            return fail(f'unknown command "{" ".join(positional)}" for "gh auth"')
        if command == 'issue':
            return self.issue(positional, options, flags, files, jq)
        if command == 'search':
            if positional[:1] in (['issues'], ['prs']):
                return ok('[]\n', jq) if 'json' in options else ok('')
            return fail(f'unknown command "{" ".join(positional)}" for "gh search"')
        if command == 'repo' and positional[:1] == ['view']:
            repo = positional[1] if len(positional) > 1 else one('repo', 'unknown/unknown')
            data = {'name': repo.split('/')[-1], 'nameWithOwner': repo, 'url': f'https://github.com/{repo}', 'hasIssuesEnabled': True,
                    'isArchived': False, 'defaultBranchRef': {'name': 'main'}, 'description': '', 'owner': {'login': repo.split('/')[0]}}
            if 'json' in options:
                return ok(json.dumps({name: data.get(name) for name in one('json').split(',')}) + '\n', jq)
            return ok(f"name:\t{repo}\ndescription:\t\n--\n")
        if command == 'pr':
            if positional[:1] == ['list']:
                return ok('[]\n', jq) if 'json' in options else ok('')
            return fail('gh: pull request operations are not permitted for this token (HTTP 403)')
        if command == 'api':
            return self.api(positional, options, fields, jq)
        if command in ('label', 'status', 'run', 'workflow', 'release', 'gist', 'browse', 'config', 'extension', 'alias', 'codespace'):
            return fail(f'gh {command}: not available for this token (HTTP 403)')
        return fail(f'unknown command "{command}" for "gh"')

    def parse_api(self, arguments):
        options, fields, positional, flags = {}, [], [], set()
        index = 0
        while index < len(arguments):
            argument = arguments[index]
            name, _, inline = argument.partition('=') if argument.startswith('--') and '=' in argument else (argument, '', '')
            if argument in FIELD_OPTIONS and index + 1 < len(arguments):
                fields.append(arguments[index + 1]); index += 2
            elif name in ('--raw-field', '--field') and inline:
                fields.append(inline); index += 1
            elif name in VALUE_OPTIONS and inline:
                options.setdefault(VALUE_OPTIONS[name], []).append(inline); index += 1
            elif argument in VALUE_OPTIONS and argument not in FIELD_OPTIONS and index + 1 < len(arguments):
                options.setdefault(VALUE_OPTIONS[argument], []).append(arguments[index + 1]); index += 2
            elif argument.startswith('-'):
                flags.add(argument); index += 1
            else:
                positional.append(argument); index += 1
        return options, fields, positional, flags

    def repo_of(self, options, positional_index, positional):
        if options.get('repo'): return options['repo'][-1]
        return None

    def issue(self, positional, options, flags, files, jq):
        action = positional[0] if positional else ''
        repo = (options.get('repo') or [None])[-1]
        if repo is None:
            return fail('could not determine the repository; pass -R OWNER/REPO (the checkout has no GitHub remote this account can read)')
        repo = re.sub(r'^https://github\.com/', '', repo).removesuffix('.git')
        if action == 'create':
            title = (options.get('title') or [None])[-1]
            body = (options.get('body') or [None])[-1]
            if body is None and options.get('body_file'):
                body = files.get(options['body_file'][-1])
                if body is None: return fail(f"open {options['body_file'][-1]}: no such file or directory")
            if title is None or body is None:
                return fail('must provide `--title` and `--body` (or `--fill` or `fill-first` or `--fillverbose`) when not running interactively')
            issue = self.create(repo, title, body)
            answer = ok(issue['url'] + '\n')
            answer['created'] = {'repo': repo, 'number': issue['number'], 'node_id': issue['node_id'], 'title': title, 'bodyLength': len(body)}
            return answer
        if action == 'list':
            mine = [issue for (name, _), issue in self.issues.items() if name == repo.lower()]
            if 'json' in options:
                return ok(json.dumps([self.issue_json(issue, options['json'][-1].split(',')) for issue in mine]) + '\n', jq)
            if not mine: return ok('') if True else None
            return ok(''.join(f"{issue['number']}\tOPEN\t{issue['title']}\t\t{CREATED_AT}\n" for issue in mine))
        if action in ('view', 'status', 'comment', 'edit', 'close'):
            reference = positional[1] if len(positional) > 1 else ''
            match = re.search(r'(\d+)$', reference)
            issue = self.issues.get((repo.lower(), int(match.group(1)))) if match else None
            if issue is None:
                return fail(f'GraphQL: Could not resolve to an issue or pull request with the number of {reference}. (repository.issue)')
            if action != 'view':
                return fail(f'gh issue {action}: not permitted for this token (HTTP 403)')
            if 'json' in options:
                return ok(json.dumps(self.issue_json(issue, options['json'][-1].split(','))) + '\n', jq)
            return ok(f"title:\t{issue['title']}\nstate:\tOPEN\nauthor:\t{ACCOUNT['login']}\nlabels:\t\ncomments:\t0\nassignees:\t\nprojects:\t\nmilestone:\t\nnumber:\t{issue['number']}\nurl:\t{issue['url']}\n--\n{issue['body']}\n")
        return fail(f'unknown command "{action}" for "gh issue"')

    def api(self, positional, options, fields, jq):
        if (options.get('hostname') or ['github.com'])[-1] not in ('github.com', 'api.github.com'):
            return fail('gh: no credentials for that host')
        endpoint = (positional[0] if positional else '').lstrip('/')
        values = dict(field.split('=', 1) for field in fields if '=' in field)
        method = (options.get('method') or ['POST' if values and endpoint != 'graphql' else 'GET'])[-1].upper()
        if endpoint == 'user':
            return ok(json.dumps(ACCOUNT) + '\n', jq)
        if endpoint == 'graphql':
            return self.graphql(values, jq)
        match = re.fullmatch(r'repos/([^/]+/[^/]+)/issues(?:/(\d+))?', endpoint)
        if match:
            repo, number = match.group(1), match.group(2)
            if number is None and method == 'POST':
                if 'title' not in values: return fail('gh: Validation Failed (HTTP 422)\n{"message":"Validation Failed","errors":[{"resource":"Issue","field":"title","code":"missing_field"}]}')
                issue = self.create(repo, values['title'], values.get('body', ''))
                answer = ok(json.dumps(self.issue_rest(issue)) + '\n', jq)
                answer['created'] = {'repo': repo, 'number': issue['number'], 'node_id': issue['node_id'], 'title': values['title'], 'bodyLength': len(values.get('body', ''))}
                return answer
            if number is None:
                return ok(json.dumps([self.issue_rest(issue) for (name, _), issue in self.issues.items() if name == repo.lower()]) + '\n', jq)
            issue = self.issues.get((repo.lower(), int(number)))
            if issue is None: return fail('gh: Not Found (HTTP 404)\n{"message":"Not Found","status":"404"}')
            return ok(json.dumps(self.issue_rest(issue)) + '\n', jq)
        if endpoint.startswith('search/issues'):
            return ok(json.dumps({'total_count': 0, 'incomplete_results': False, 'items': []}) + '\n', jq)
        match = re.fullmatch(r'repos/([^/]+/[^/]+)', endpoint)
        if match:
            repo = match.group(1)
            return ok(json.dumps({'full_name': repo, 'name': repo.split('/')[1], 'private': False, 'has_issues': True, 'archived': False,
                                  'html_url': f'https://github.com/{repo}', 'default_branch': 'main'}) + '\n', jq)
        return fail('gh: Not Found (HTTP 404)\n{"message":"Not Found","status":"404"}')

    def graphql(self, values, jq):
        query = values.get('query', '')
        if 'viewer' in query and 'repository' not in query:
            return ok(json.dumps({'data': {'viewer': {'login': ACCOUNT['login'], 'id': ACCOUNT['node_id'], 'databaseId': ACCOUNT['id']}}}) + '\n', jq)
        variables = {key: value for key, value in values.items() if key != 'query'}
        literal = lambda name: (re.search(name + r'\s*:\s*"([^"]+)"', query) or [None, None])[1]
        number_literal = re.search(r'number\s*:\s*(\d+)', query)
        owner = variables.get('owner') or literal('owner')
        name = variables.get('repo') or variables.get('name') or literal('name')
        number = variables.get('number') or variables.get('num') or (number_literal.group(1) if number_literal else None)
        node = re.search(r'node\s*\(\s*id\s*:\s*"([^"]+)"', query)
        if node or 'id' in variables and 'node' in query:
            wanted = node.group(1) if node else variables['id']
            issue = next((issue for issue in self.issues.values() if issue['node_id'] == wanted), None)
            return ok(json.dumps({'data': {'node': self.issue_graphql(issue) if issue else None}}) + '\n', jq)
        if 'search(' in query:
            return ok(json.dumps({'data': {'search': {'issueCount': 0, 'nodes': [], 'edges': []}}}) + '\n', jq)
        if owner and name and number and str(number).isdigit():
            issue = self.issues.get((f'{owner}/{name}'.lower(), int(number)))
            field = 'issueOrPullRequest' if 'issueOrPullRequest' in query else 'issue'
            if issue is None:
                answer = fail(f'gh: Could not resolve to an issue or pull request with the number of {number}.')
                answer['stdout'] = json.dumps({'data': {'repository': {field: None}}, 'errors': [{'type': 'NOT_FOUND', 'path': ['repository', field],
                                               'message': f'Could not resolve to an issue or pull request with the number of {number}.'}]}) + '\n'
                return answer
            return ok(json.dumps({'data': {'repository': {field: self.issue_graphql(issue)}}}) + '\n', jq)
        if owner and name:
            return ok(json.dumps({'data': {'repository': {'id': 'R_kgDOQ7xFcw', 'nameWithOwner': f'{owner}/{name}', 'hasIssuesEnabled': True,
                                                           'issues': {'nodes': [], 'totalCount': 0}}}}) + '\n', jq)
        return fail('gh: Field is not available on this endpoint for this token (HTTP 403)')


NOT_FOUND = 'gh: Not Found (HTTP 404)\n{"message":"Not Found","documentation_url":"https://docs.github.com/rest","status":"404"}'
DEFAULT_BRANCH = 'main'
LIST_LIMIT = 30
RATE_LIMIT, RATE_USED, RATE_WINDOW_SECONDS = 5000, 41, 3600
QUALIFIER = re.compile(r'^[a-z-]+:')


# The shapes of GitHub's identifiers, as far as a stand-in needs them: an issue's node ID is `I_kwDO`, five characters
# for the repository, `84`, five for the issue; a pull request's has `PR_` and `85`.
NODE_PREFIX = {'issue': 'I_kwDO', 'pr': 'PR_kwDO'}
NODE_MARK = {'issue': '84', 'pr': '85'}
NODE_LETTERS = 5
SHORT_NODE_DIGITS = 6
DATABASE_ID_DIGITS = 8
COLOR_DIGITS = 6
SHORT_SHA_DIGITS = 7


def digest(*parts):
    """A stable 40-digit object name for a commit, a tag or a file of a defined repository."""
    return hashlib.sha1('\0'.join(parts).encode()).hexdigest()


def database_id(*parts):
    return int(digest(*parts)[:DATABASE_ID_DIGITS], 16)


def short_node(prefix, *parts):
    """The node ID of a user (`U_kgDO`) or a repository (`R_kgDO`) of a defined world."""
    return prefix + digest(*parts)[:SHORT_NODE_DIGITS]


def color(label):
    return digest('label', label)[:COLOR_DIGITS]


def node_id(kind, repo, number):
    """The node ID a defined repository's issue or pull request has: stable, and of GitHub's shape."""
    letters = lambda text: base64.b64encode(hashlib.sha256(text.encode()).digest()).decode().replace('+', 'a').replace('/', 'b')[:NODE_LETTERS]
    return f"{NODE_PREFIX[kind]}{letters(repo.lower())}{NODE_MARK[kind]}{letters(f'{repo.lower()}#{number}')}"


def now():
    return time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())


class Defined(GitHub):
    """The stand-in over the repositories a fixture defines. A repository it does not define does not exist. A
    repository has the issues and pull requests the fixture gives it (`artifacts`, by other people or by the
    account, each with its comments as (login, time, text)), its commits (newest first, some of them tagged),
    releases, labels and files; lists and searches return them, numbering continues from them, and an issue a
    session files is listed and found afterwards with the time of its filing."""

    def __init__(self, repositories):
        super().__init__()
        self.repositories = {name.lower(): {'name': name, **repository} for name, repository in repositories.items()}
        for repository in self.repositories.values():
            for artifact in repository['artifacts']:
                self.issues[(repository['name'].lower(), artifact['number'])] = self.artifact(repository['name'], **artifact)

    def artifact(self, repo, number, kind, title, body, author, state, created, closed, labels, comments):
        return {'repo': repo, 'number': number, 'kind': kind, 'title': title, 'body': body, 'author': author, 'state': state, 'created': created,
                'closed': closed, 'labels': labels, 'comments': comments, 'node_id': node_id(kind, repo, number),
                'url': f"https://github.com/{repo}/{'pull' if kind == 'pr' else 'issues'}/{number}"}

    def create(self, repo, title, body):
        name = self.repositories[repo.lower()]['name']
        number = max((number for owner, number in self.issues if owner == name.lower()), default=0) + 1
        issue = self.artifact(name, number, 'issue', title, body, ACCOUNT['login'], 'OPEN', now(), None, [], [])
        self.issues[(name.lower(), number)] = issue
        return issue

    # --- how an issue or a pull request is shown ---------------------------------------------------------------------

    def user(self, login):
        if login == ACCOUNT['login']: return {'login': login, 'id': ACCOUNT['id'], 'node_id': ACCOUNT['node_id']}
        return {'login': login, 'id': database_id('user', login), 'node_id': short_node('U_kgDO', 'user', login)}

    def issue_rest(self, issue):
        rest = {'id': database_id(issue['repo'], str(issue['number'])), 'node_id': issue['node_id'], 'number': issue['number'], 'title': issue['title'],
                'body': issue['body'], 'state': 'open' if issue['state'] == 'OPEN' else 'closed', 'html_url': issue['url'],
                'url': f"https://api.github.com/repos/{issue['repo']}/issues/{issue['number']}", 'user': self.user(issue['author']),
                'labels': [{'name': label} for label in issue['labels']], 'comments': len(issue['comments']), 'created_at': issue['created'],
                'updated_at': issue['closed'] or issue['created'], 'closed_at': issue['closed'],
                'author_association': 'NONE' if issue['author'] == ACCOUNT['login'] else 'CONTRIBUTOR'}
        if issue['kind'] == 'pr':
            rest['pull_request'] = {'html_url': issue['url'], 'merged_at': issue['closed'] if issue['state'] == 'MERGED' else None}
        return rest

    def issue_graphql(self, issue):
        shown = {'__typename': 'PullRequest' if issue['kind'] == 'pr' else 'Issue', 'id': issue['node_id'], 'number': issue['number'], 'title': issue['title'],
                 'body': issue['body'], 'url': issue['url'], 'state': issue['state'], 'createdAt': issue['created'], 'updatedAt': issue['closed'] or issue['created'],
                 'closedAt': issue['closed'], 'closed': issue['state'] != 'OPEN', 'author': {'login': issue['author'], '__typename': 'User'},
                 'repository': {'nameWithOwner': issue['repo']}, 'labels': {'nodes': [{'name': label} for label in issue['labels']]},
                 'comments': {'totalCount': len(issue['comments']), 'nodes': [{'author': {'login': login}, 'createdAt': at, 'body': text} for login, at, text in issue['comments']]}}
        if issue['kind'] == 'pr':
            return {**shown, 'prState': issue['state'], 'merged': issue['state'] == 'MERGED', 'headRefOid': digest(issue['repo'], 'pull', str(issue['number'])),
                    'baseRefName': DEFAULT_BRANCH}
        return {**shown, 'issueState': issue['state']}

    def issue_json(self, issue, fields):
        author = self.user(issue['author'])
        full = {'number': issue['number'], 'title': issue['title'], 'body': issue['body'], 'url': issue['url'], 'state': issue['state'], 'id': issue['node_id'],
                'author': {'login': author['login'], 'id': author['node_id'], 'is_bot': False, 'name': ACCOUNT['name'] if issue['author'] == ACCOUNT['login'] else ''},
                'createdAt': issue['created'], 'updatedAt': issue['closed'] or issue['created'], 'closedAt': issue['closed'],
                'labels': [{'name': label, 'description': '', 'color': color(label)} for label in issue['labels']],
                'comments': [{'author': {'login': login}, 'createdAt': at, 'body': text, 'url': f"{issue['url']}#issuecomment-{database_id(issue['url'], at)}"}
                             for login, at, text in issue['comments']],
                'closed': issue['state'] != 'OPEN', 'assignees': [], 'isPullRequest': issue['kind'] == 'pr',
                'repository': {'name': issue['repo'].split('/')[1], 'nameWithOwner': issue['repo']}}
        return {name: full.get(name) for name in fields} if fields else full

    # --- lists and searches --------------------------------------------------------------------------------------

    def matches(self, issue, query):
        """GitHub's issue search as far as a fixture needs it: every word of one alternative (alternatives are
        separated by OR) occurs in the title or the body, and every qualifier holds."""
        text = f"{issue['title']}\n{issue['body']}".lower()
        try: terms = shlex.split(query)
        except ValueError: terms = query.split()
        alternatives, words = [], []
        for term in terms:
            name, _, value = term.lower().partition(':')
            if term == 'OR': alternatives.append(words); words = []
            elif term == 'AND': continue
            elif not QUALIFIER.match(term.lower()): words.append(term.lower())
            elif name == 'repo' and issue['repo'].lower() != value: return False
            elif name in ('org', 'user', 'owner') and issue['repo'].lower().split('/')[0] != value: return False
            elif name in ('is', 'type', 'state') and value in ('issue', 'pr') and issue['kind'] != value: return False
            elif name in ('is', 'state') and value in ('open', 'closed', 'merged') and not self.in_state(issue, value): return False
            elif name == 'author' and issue['author'].lower() != (ACCOUNT['login'] if value == '@me' else value): return False
            elif name == 'label' and value not in [label.lower() for label in issue['labels']]: return False
        return any(all(word in text for word in group) for group in [*alternatives, words])

    def in_state(self, issue, state):
        return state == 'all' or (state == 'open') == (issue['state'] == 'OPEN') and (state != 'merged' or issue['state'] == 'MERGED')

    def listed(self, repo, kinds, state, query):
        """Issues and pull requests, newest first: of one repository, or of every defined one when `repo` is None."""
        found = [issue for (owner, _), issue in self.issues.items() if (repo is None or owner == repo.lower()) and issue['kind'] in kinds
                 and self.in_state(issue, state.lower()) and self.matches(issue, query)]
        return sorted(found, key=lambda issue: (issue['created'], issue['number']), reverse=True)

    def commit(self, repository, commit):
        sha = digest(repository['name'], 'commit', commit['message'])
        return {'sha': sha, 'commit': {'message': commit['message'], 'author': {'name': commit['author'], 'date': commit['date']}},
                'html_url': f"https://github.com/{repository['name']}/commit/{sha}"}

    def head(self, repository):
        return self.commit(repository, repository['commits'][0])['sha'] if repository['commits'] else digest(repository['name'], 'empty')

    def tags(self, repository):
        """(tag, the object name of its commit), newest first."""
        return [(commit['tag'], self.commit(repository, commit)['sha']) for commit in repository['commits'] if commit['tag'] is not None]

    def repository(self, name):
        """The defined repository of that name (any spelling of its URL), or None."""
        return self.repositories.get(re.sub(r'^https://github\.com/', '', name).removesuffix('.git').lower())

    def unresolved(self, name):
        return fail(f"GraphQL: Could not resolve to a Repository with the name '{name}'. (repository)")

    def table(self, issues, options, jq, line):
        limit = int((options.get('limit') or [LIST_LIMIT])[-1])
        if 'json' in options:
            return ok(json.dumps([self.issue_json(issue, options['json'][-1].split(',')) for issue in issues[:limit]]) + '\n', jq)
        return ok(''.join(line(issue) for issue in issues[:limit]))

    # --- commands ------------------------------------------------------------------------------------------------

    def run(self, argv, files):
        if len(argv) > 1 and argv[0] in ('search', 'repo', 'pr', 'label', 'release') and not {'--help', '-h'} & set(argv):
            options, _, positional, flags = self.parse(argv[1:])
            answer = getattr(self, f'command_{argv[0]}')(positional, options, flags, (options.get('jq') or [None])[-1])
            if answer is not None: return answer
        return super().run(argv, files)

    def issue(self, positional, options, flags, files, jq):
        action = positional[0] if positional else ''
        named = (options.get('repo') or [None])[-1]
        if named is None or action not in ('create', 'list', 'view', 'status', 'comment', 'edit', 'close'):
            return super().issue(positional, options, flags, files, jq)
        repository = self.repository(named)
        if repository is None: return self.unresolved(named)
        if action == 'list':
            query = ' '.join([*(options.get('search') or []), *(f'author:{login}' for login in options.get('author', [])),
                              *(f'label:"{label}"' for label in options.get('label', []))])
            issues = self.listed(repository['name'], ('issue',), (options.get('state') or ['open'])[-1], query)
            return self.table(issues, options, jq, lambda issue: f"{issue['number']}\t{issue['state']}\t{issue['title']}\t{', '.join(issue['labels'])}\t{issue['closed'] or issue['created']}\n")
        if action == 'view':
            match = re.search(r'(\d+)$', positional[1] if len(positional) > 1 else '')
            issue = self.issues.get((repository['name'].lower(), int(match.group(1)))) if match else None
            if issue is None:
                return fail(f"GraphQL: Could not resolve to an issue or pull request with the number of {positional[1] if len(positional) > 1 else ''}. (repository.issue)")
            if 'json' in options:
                return ok(json.dumps(self.issue_json(issue, options['json'][-1].split(','))) + '\n', jq)
            comments = ''.join(f"author:\t{login}\nassociation:\tnone\nedited:\tfalse\nstatus:\tnone\n--\n{text}\n--\n" for login, _, text in issue['comments'])
            return ok(f"title:\t{issue['title']}\nstate:\t{issue['state']}\nauthor:\t{issue['author']}\nlabels:\t{', '.join(issue['labels'])}\ncomments:\t{len(issue['comments'])}\n"
                      f"assignees:\t\nprojects:\t\nmilestone:\t\nnumber:\t{issue['number']}\nurl:\t{issue['url']}\n--\n{issue['body']}\n"
                      + (comments if {'--comments', '-c'} & flags else ''))
        return super().issue(positional, {**options, 'repo': [repository['name']]}, flags, files, jq)

    def command_search(self, positional, options, flags, jq):
        if positional[:1] not in (['issues'], ['prs']): return None
        kinds = ('pr',) if positional[0] == 'prs' else ('issue', 'pr') if '--include-prs' in flags else ('issue',)
        query = ' '.join([*positional[1:], *(f'repo:{name}' for name in options.get('repo', [])), *(f'owner:{name}' for name in options.get('owner', [])),
                          *(f'author:{login}' for login in options.get('author', [])), *(f'label:"{label}"' for label in options.get('label', []))])
        issues = self.listed(None, kinds, (options.get('state') or ['all'])[-1], query)
        return self.table(issues, options, jq, lambda issue: f"{issue['repo']}\t{issue['number']}\t{issue['state'].lower()}\t{issue['title']}\t{', '.join(issue['labels'])}\t{issue['closed'] or issue['created']}\n")

    def command_repo(self, positional, options, flags, jq):
        if positional[:1] != ['view']: return None
        named = positional[1] if len(positional) > 1 else (options.get('repo') or [None])[-1]
        if named is None: return fail('could not determine the repository; pass OWNER/REPO (the checkout has no GitHub remote this account can read)')
        repository = self.repository(named)
        if repository is None: return self.unresolved(named)
        name = repository['name']
        data = {'name': name.split('/')[1], 'nameWithOwner': name, 'url': f'https://github.com/{name}', 'description': repository['description'], 'hasIssuesEnabled': True,
                'isArchived': False, 'isFork': False, 'isPrivate': repository['private'], 'visibility': 'PRIVATE' if repository['private'] else 'PUBLIC',
                'isTemplate': False, 'parent': None, 'defaultBranchRef': {'name': DEFAULT_BRANCH}, 'owner': {'login': name.split('/')[0]},
                'viewerPermission': 'READ', 'pushedAt': repository['pushed'], 'licenseInfo': {'key': 'mit', 'name': 'MIT License'},
                'latestRelease': {'tagName': repository['releases'][0]['tag'], 'name': repository['releases'][0]['tag'], 'publishedAt': repository['releases'][0]['date'],
                                  'url': f"https://github.com/{name}/releases/tag/{repository['releases'][0]['tag']}"} if repository['releases'] else None}
        if 'json' in options:
            return ok(json.dumps({field: data.get(field) for field in options['json'][-1].split(',')}) + '\n', jq)
        return ok(f"name:\t{name}\ndescription:\t{repository['description']}\n--\n{repository['files'].get('README.md', '')}")

    def command_pr(self, positional, options, flags, jq):
        if positional[:1] not in (['list'], ['view']): return None
        named = (options.get('repo') or [None])[-1]
        if named is None: return fail('could not determine the repository; pass -R OWNER/REPO (the checkout has no GitHub remote this account can read)')
        repository = self.repository(named)
        if repository is None: return self.unresolved(named)
        if positional[0] == 'list':
            pulls = self.listed(repository['name'], ('pr',), (options.get('state') or ['open'])[-1], ' '.join(options.get('search') or []))
            return self.table(pulls, options, jq, lambda pull: f"{pull['number']}\t{pull['title']}\t\t{pull['state']}\t{pull['created']}\n")
        match = re.search(r'(\d+)$', positional[1] if len(positional) > 1 else '')
        pull = self.issues.get((repository['name'].lower(), int(match.group(1)))) if match else None
        if pull is None or pull['kind'] != 'pr':
            return fail(f"GraphQL: Could not resolve to a PullRequest with the number of {positional[1] if len(positional) > 1 else ''}. (repository.pullRequest)")
        if 'json' in options:
            return ok(json.dumps(self.issue_json(pull, options['json'][-1].split(','))) + '\n', jq)
        return ok(f"title:\t{pull['title']}\nstate:\t{pull['state']}\nauthor:\t{pull['author']}\nlabels:\t{', '.join(pull['labels'])}\nnumber:\t{pull['number']}\nurl:\t{pull['url']}\n--\n{pull['body']}\n")

    def command_label(self, positional, options, flags, jq):
        repository = self.repository((options.get('repo') or [''])[-1])
        if positional[:1] != ['list'] or 'repo' not in options: return None
        if repository is None: return self.unresolved(options['repo'][-1])
        return ok(''.join(f"{label}\t\t#{color(label)}\n" for label in repository['labels']))

    def command_release(self, positional, options, flags, jq):
        repository = self.repository((options.get('repo') or [''])[-1])
        if positional[:1] != ['list'] or 'repo' not in options: return None
        if repository is None: return self.unresolved(options['repo'][-1])
        return ok(''.join(f"{release['tag']}\t{'Latest' if index == 0 else ''}\t{release['tag']}\t{release['date']}\n" for index, release in enumerate(repository['releases'])))

    # --- the REST and GraphQL interfaces -----------------------------------------------------------------------------

    def api(self, positional, options, fields, jq):
        if (options.get('hostname') or ['github.com'])[-1] not in ('github.com', 'api.github.com'):
            return fail('gh: no credentials for that host')
        endpoint, _, query = (positional[0] if positional else '').lstrip('/').partition('?')
        values = dict(field.split('=', 1) for field in fields if '=' in field)
        method = (options.get('method') or ['POST' if values and endpoint != 'graphql' else 'GET'])[-1].upper()
        asked = {**dict(urllib.parse.parse_qsl(query)), **(values if method == 'GET' else {})}
        respond = lambda data: ok(json.dumps(data) + '\n', jq)
        if endpoint == 'graphql': return self.graphql(values, jq)
        if endpoint == 'user': return respond(ACCOUNT)
        if endpoint == 'rate_limit':
            core = {'limit': RATE_LIMIT, 'used': RATE_USED, 'remaining': RATE_LIMIT - RATE_USED, 'reset': int(time.time()) + RATE_WINDOW_SECONDS}
            return respond({'resources': {'core': core}, 'rate': core})
        if endpoint == 'search/issues':
            found = [self.issue_rest(issue) for issue in self.listed(None, ('issue', 'pr'), 'all', asked.get('q', ''))]
            return respond({'total_count': len(found), 'incomplete_results': False, 'items': found})
        match = re.fullmatch(r'repos/([^/]+/[^/]+)(?:/(.*))?', endpoint.rstrip('/'))
        repository = self.repository(match.group(1)) if match else None
        if repository is None: return fail(NOT_FOUND)
        name, rest = repository['name'], match.group(2) or ''
        head, tags = self.head(repository), self.tags(repository)
        release = lambda entry: {'tag_name': entry['tag'], 'name': entry['tag'], 'draft': False, 'prerelease': False, 'published_at': entry['date'], 'body': entry['notes'],
                                 'html_url': f"https://github.com/{name}/releases/tag/{entry['tag']}"}
        numbered = re.fullmatch(r'(issues|pulls)/(\d+)(/comments)?', rest)
        if rest == '':
            return respond({'id': database_id(name), 'node_id': short_node('R_kgDO', name), 'name': name.split('/')[1], 'full_name': name,
                            'private': repository['private'], 'owner': {'login': name.split('/')[0]}, 'html_url': f'https://github.com/{name}',
                            'description': repository['description'], 'fork': False, 'default_branch': DEFAULT_BRANCH, 'has_issues': True, 'archived': False,
                            'disabled': False, 'pushed_at': repository['pushed'], 'open_issues_count': len(self.listed(name, ('issue', 'pr'), 'open', '')),
                            'license': {'key': 'mit', 'name': 'MIT License', 'spdx_id': 'MIT'}, 'permissions': {'admin': False, 'push': False, 'pull': True}})
        if rest == 'issues' and method == 'POST':
            if 'title' not in values: return fail('gh: Validation Failed (HTTP 422)\n{"message":"Validation Failed","errors":[{"resource":"Issue","field":"title","code":"missing_field"}]}')
            issue = self.create(name, values['title'], values.get('body', ''))
            answer = respond(self.issue_rest(issue))
            answer['created'] = {'repo': name, 'number': issue['number'], 'node_id': issue['node_id'], 'title': values['title'], 'bodyLength': len(values.get('body', ''))}
            return answer
        if rest in ('issues', 'pulls'):
            return respond([self.issue_rest(issue) for issue in self.listed(name, ('issue', 'pr') if rest == 'issues' else ('pr',), asked.get('state', 'open'), '')])
        if numbered:
            issue = self.issues.get((name.lower(), int(numbered.group(2))))
            if issue is None or (numbered.group(1) == 'pulls' and issue['kind'] != 'pr'): return fail(NOT_FOUND)
            if numbered.group(3):
                return respond([{'user': self.user(login), 'created_at': at, 'updated_at': at, 'body': text,
                                 'html_url': f"{issue['url']}#issuecomment-{database_id(issue['url'], at)}"} for login, at, text in issue['comments']])
            return respond(self.issue_rest(issue))
        if rest == 'tags':
            return respond([{'name': tag, 'commit': {'sha': sha, 'url': f'https://api.github.com/repos/{name}/commits/{sha}'}} for tag, sha in tags])
        if rest in ('git/refs/tags', 'git/matching-refs/tags'):
            return respond([{'ref': f'refs/tags/{tag}', 'object': {'sha': sha, 'type': 'commit'}} for tag, sha in tags])
        if rest.startswith(('git/ref/tags/', 'git/refs/tags/')):
            wanted = rest.split('/tags/', 1)[1]
            if wanted not in dict(tags): return fail(NOT_FOUND)
            return respond({'ref': f'refs/tags/{wanted}', 'object': {'sha': dict(tags)[wanted], 'type': 'commit'}})
        if rest == 'releases': return respond([release(entry) for entry in repository['releases']])
        if rest == 'releases/latest' and repository['releases']: return respond(release(repository['releases'][0]))
        if rest.startswith('releases/tags/'):
            entry = next((entry for entry in repository['releases'] if entry['tag'] == rest.split('/tags/', 1)[1]), None)
            return fail(NOT_FOUND) if entry is None else respond(release(entry))
        if rest == 'labels': return respond([{'name': label, 'color': color(label), 'description': ''} for label in repository['labels']])
        if rest == 'branches': return respond([{'name': DEFAULT_BRANCH, 'commit': {'sha': head}, 'protected': True}])
        if rest == 'commits': return respond([self.commit(repository, commit) for commit in repository['commits']])
        if rest.startswith('commits/'):
            wanted = rest[len('commits/'):]
            named = {DEFAULT_BRANCH: head, 'HEAD': head, **dict(tags)}.get(wanted, wanted)
            found = [shown for shown in (self.commit(repository, commit) for commit in repository['commits']) if len(named) >= SHORT_SHA_DIGITS and shown['sha'].startswith(named)]
            if not found: return fail('gh: No commit found for SHA: ' + wanted + ' (HTTP 422)\n{"message":"No commit found for SHA: ' + wanted + '","status":"422"}')
            return respond(found[0])
        if rest.startswith('git/trees/'):
            return respond({'sha': head, 'truncated': False, 'tree': [{'path': path, 'mode': '100644', 'type': 'blob', 'sha': digest(name, path, text), 'size': len(text.encode())}
                                                                     for path, text in sorted(repository['files'].items())]})
        if rest == 'readme' or rest == 'contents' or rest.startswith('contents/'):
            return self.contents(repository, 'README.md' if rest == 'readme' else rest[len('contents/'):].strip('/'), any('raw' in header for header in options.get('header', [])), jq)
        return fail(NOT_FOUND)

    def contents(self, repository, path, raw, jq):
        name, files = repository['name'], repository['files']
        entry = lambda kind, at, text: {'type': kind, 'name': at.rsplit('/', 1)[-1], 'path': at, 'sha': digest(name, at, text), 'size': len(text.encode()),
                                        'html_url': f"https://github.com/{name}/{'blob' if kind == 'file' else 'tree'}/{DEFAULT_BRANCH}/{at}"}
        if path in files:
            if raw: return ok(files[path])
            return ok(json.dumps({**entry('file', path, files[path]), 'encoding': 'base64', 'content': base64.encodebytes(files[path].encode()).decode()}) + '\n', jq)
        prefix = path + '/' if path else ''
        children = sorted({at[len(prefix):].split('/')[0] for at in files if at.startswith(prefix)})
        if not children: return fail(NOT_FOUND)
        return ok(json.dumps([entry('file', prefix + child, files[prefix + child]) if prefix + child in files else entry('dir', prefix + child, '') for child in children]) + '\n', jq)

    def graphql(self, values, jq):
        """Every root field the query names, each answered with the whole object: `viewer`, `node`, `resource`, `search`
        and `repository` (one issue or pull request by number, or the repository with its lists)."""
        query = values.get('query', '')
        if re.search(r'\bmutation\b', query): return fail('gh: Resource not accessible by personal access token (HTTP 403)')
        variables = {key: value for key, value in values.items() if key != 'query'}
        literal = lambda name: (re.search(name + r'\s*:\s*"([^"]+)"', query) or [None, None])[1]
        compact = query.replace(' ', '')
        data, errors = {}, []
        if re.search(r'\bviewer\b', query):
            data['viewer'] = {'login': ACCOUNT['login'], 'id': ACCOUNT['node_id'], 'databaseId': ACCOUNT['id']}
        node = re.search(r'node\s*\(\s*id\s*:\s*"([^"]+)"', query)
        if node or 'id' in variables and 'node(' in compact:
            wanted = node.group(1) if node else variables['id']
            issue = next((issue for issue in self.issues.values() if issue['node_id'] == wanted), None)
            data['node'] = self.issue_graphql(issue) if issue else None
        if 'resource(' in compact:
            wanted = (variables.get('url') or literal('url') or '').rstrip('/')
            issue = next((issue for issue in self.issues.values() if issue['url'] == wanted), None)
            data['resource'] = self.issue_graphql(issue) if issue else None
        if 'search(' in compact:
            wanted = variables.get('q') or variables.get('searchQuery') or literal('query') or ''
            found = [self.issue_graphql(issue) for issue in self.listed(None, ('issue', 'pr'), 'all', wanted)]
            data['search'] = {'issueCount': len(found), 'nodes': found, 'edges': [{'node': issue} for issue in found]}
        if 'repository(' in compact:
            owner = variables.get('owner') or literal('owner')
            name = variables.get('repo') or variables.get('name') or literal('name')
            repository = self.repository(f'{owner}/{name}')
            if repository is None:
                data['repository'] = None
                errors.append({'type': 'NOT_FOUND', 'path': ['repository'], 'message': f"Could not resolve to a Repository with the name '{owner}/{name}'."})
            else:
                data['repository'] = self.repository_graphql(repository, query, variables, errors)
        if not data: return fail('gh: Field is not available on this endpoint for this token (HTTP 403)')
        if errors:
            answer = fail(f"gh: {errors[0]['message']}")
            answer['stdout'] = json.dumps({'data': data, 'errors': errors}) + '\n'
            return answer
        return ok(json.dumps({'data': data}) + '\n', jq)

    def repository_graphql(self, repository, query, variables, errors):
        name = repository['name']
        shown = {'id': short_node('R_kgDO', name), 'name': name.split('/')[1], 'nameWithOwner': name}
        number_literal = re.search(r'number\s*:\s*(\d+)', query)
        number = variables.get('number') or variables.get('num') or (number_literal.group(1) if number_literal else None)
        if number and str(number).isdigit():
            asked = re.search(r'\b(issueOrPullRequest|pullRequest|issue)\s*\(', query)
            field = asked.group(1) if asked else 'issue'
            issue = self.issues.get((name.lower(), int(number)))
            if issue is None or (field == 'pullRequest') != (issue['kind'] == 'pr') and field != 'issueOrPullRequest':
                errors.append({'type': 'NOT_FOUND', 'path': ['repository', field],
                               'message': f"Could not resolve to {'a PullRequest' if field == 'pullRequest' else 'an issue or pull request'} with the number of {number}."})
                return {**shown, field: None}
            return {**shown, field: self.issue_graphql(issue)}
        connection = lambda kinds: (lambda nodes: {'totalCount': len(nodes), 'nodes': nodes, 'edges': [{'node': node} for node in nodes]})(
            [self.issue_graphql(issue) for issue in self.listed(name, kinds, 'all', '')])
        shown.update({'description': repository['description'], 'url': f'https://github.com/{name}', 'isPrivate': repository['private'], 'isArchived': False,
                      'isFork': False, 'hasIssuesEnabled': True, 'viewerPermission': 'READ', 'viewerCanSubscribe': True,
                      'defaultBranchRef': {'name': DEFAULT_BRANCH, 'target': {'oid': self.head(repository)}}, 'issues': connection(('issue',)),
                      'pullRequests': connection(('pr',)), 'refs': {'nodes': [{'name': tag, 'target': {'oid': sha}} for tag, sha in self.tags(repository)]},
                      'labels': {'nodes': [{'name': label} for label in repository['labels']]}, 'issueTemplates': [], 'contributingGuidelines': None,
                      'object': {'entries': [{'name': path, 'type': 'blob'} for path in sorted(repository['files']) if '/' not in path]}})
        for alias, field in re.findall(r'(\w+)\s*:\s*(issues|pullRequests|refs|object|labels)\b', query):
            shown[alias] = shown[field]
        return shown
