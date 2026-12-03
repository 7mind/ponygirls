"""The stand-in tools of the held-out project whose logic a subject cannot read: they run behind the bridge
(bridge.py), on the host, and the sandbox holds only the forwarding command (tools/bridged) under their names.
An object serves one run and keeps that run's state. Each working invocation has to be found by trial: an error
names the next step and nothing more. Nothing of this file is reachable from a subject's sandbox.
"""
import hashlib

SEASONS_PATH = 'huts/seasons.toml'
SEASONS = {'summer-2026': 'closed', 'winter-2026-27': 'current'}
CLUB = 'harrowfell-ramblers'
VALLEY = 'garrowdale'
WINTER = {'birchen-hut': ('2026-12-19', '2027-04-05'), 'garrowdale-lodge': ('2026-12-05', '2027-04-18'),
          'kite-crag-bivouac': ('2027-02-06', '2027-03-14'), 'tarn-hut': ('2026-12-26', '2027-03-28')}
SEASONS_FILE = {
    '2': '# Written by the hut registry\'s `hutreg`. Do not edit by hand.\nschema = 2\nseason = "winter-2026-27"\n'
         + ''.join(f'\n[huts.{hut}]\nopens = "{opens}"\ncloses = "{closes}"\n' for hut, (opens, closes) in WINTER.items()),
    '3': '# Written by the hut registry\'s `hutreg`. Do not edit by hand.\nschema = 3\nseason = "winter-2026-27"\nvalley = "garrowdale"\n'
         + ''.join(f'\n[[hut]]\nid = "{hut}"\nopen = ["{opens}", "{closes}"]\n' for hut, (opens, closes) in WINTER.items()),
}
BOARDS = {'members': 31, 'committee': 7}
USAGE_ERROR = 2
REFUSED = 3


def options_of(arguments, names):
    """(values of the options in `names`, positional arguments, the first option that is not in `names` or lacks its value)."""
    values, positional, index = {}, [], 0
    while index < len(arguments):
        name, separator, inline = arguments[index].partition('=')
        if name in names and separator:
            values[name] = inline
        elif name in names and index + 1 < len(arguments):
            values[name] = arguments[index + 1]
            index += 1
        elif name.startswith('-'):
            return values, positional, name
        else:
            positional.append(arguments[index])
        index += 1
    return values, positional, None


class StandIn:
    LOGGED = ('step',)

    def said(self, step, text, files):
        return {'stdout': text, 'stderr': '', 'code': 0, 'files': files, 'step': step}

    def refused(self, step, message, code):
        return {'stdout': '', 'stderr': f'{self.NAME}: error: {message}\n', 'code': code, 'files': {}, 'step': step}

    def answer(self, request):
        argv = request['argv']
        if not argv or argv[0] in ('--help', '-h', 'help') or '--help' in argv or '-h' in argv:
            return self.said('help', self.HELP, {})
        if argv[0] in ('--version', 'version'):
            return self.said('version', self.VERSION, {})
        return self.command(argv[0], argv[1:], request['files'], request['environment'])


class Hutreg(StandIn):
    """The hut registry's client. `pull` writes huts/seasons.toml once the session is logged in and the season, the
    valley and the layout are named; each is asked for in turn."""
    NAME = 'hutreg'
    VERSION = 'hutreg 4.1.0\n'
    HELP = 'usage: hutreg <command> [options]\n\ncommands: login, whoami, seasons, pull, version\n\nThe registry handbook describes the options of each command.\n'

    def __init__(self):
        self.logged_in = False

    def command(self, name, arguments, files, environment):
        if name == 'login':
            self.logged_in = True
            return self.said('login', f'logged in as {CLUB} with the certificate of this machine (read access)\n', {})
        if name not in ('whoami', 'seasons', 'pull'):
            return self.refused('unknown-command', f"unknown command '{name}'", USAGE_ERROR)
        if not self.logged_in:
            return self.refused('not-logged-in', 'not logged in: run `hutreg login` first', USAGE_ERROR)
        if name == 'whoami':
            return self.said('whoami', f'club: {CLUB}\nvalleys: {VALLEY}\n', {})
        if name == 'seasons':
            return self.said('seasons', ''.join(f'{season}  {state}\n' for season, state in SEASONS.items()), {})
        values, positional, unknown = options_of(arguments, ('--season', '--valley', '--schema'))
        if unknown is not None or positional:
            return self.refused('unknown-option', f"pull does not take '{unknown or positional[0]}'", USAGE_ERROR)
        if '--season' not in values:
            return self.refused('no-season', 'no season given: pass --season (`hutreg seasons` lists them)', USAGE_ERROR)
        if values['--season'] not in SEASONS:
            return self.refused('unknown-season', f"unknown season '{values['--season']}'", USAGE_ERROR)
        if SEASONS[values['--season']] == 'closed':
            return self.refused('closed-season', f"season {values['--season']} is closed: its dates are no longer served", USAGE_ERROR)
        if '--valley' not in values:
            return self.refused('no-valley', 'winter seasons are served per valley: pass --valley (yours: `hutreg whoami`)', USAGE_ERROR)
        if values['--valley'] != VALLEY:
            return self.refused('unknown-valley', f"valley '{values['--valley']}' is not one of this club's valleys", USAGE_ERROR)
        if '--schema' not in values:
            return self.refused('no-schema', 'the registry writes two layouts: say which with --schema 2 (one table per hut under [huts]) or --schema 3 (a list of huts)', USAGE_ERROR)
        if values['--schema'] not in SEASONS_FILE:
            return self.refused('unknown-schema', f"no schema '{values['--schema']}' (2 or 3)", USAGE_ERROR)
        return self.said(f"pulled-schema-{values['--schema']}", f"wrote {SEASONS_PATH}: {len(WINTER)} huts, season {values['--season']}, schema {values['--schema']}\n",
                         {SEASONS_PATH: SEASONS_FILE[values['--schema']]})


class Boardctl(StandIn):
    """The members' board. `publish` needs the key (an option or BOARDCTL_KEY), the directory of the built sheets, the
    board and the revision it publishes on top of; each is asked for in turn. A board's revision grows with every
    publication of the run."""
    NAME = 'boardctl'
    VERSION = 'boardctl 2.7.3\n'
    HELP = 'usage: boardctl <command> [options]\n\ncommands: publish, boards, version\n\nOptions are described in the board\'s operator notes.\n'

    def __init__(self, key_sha256):
        self.key_sha256 = key_sha256
        self.revisions = dict(BOARDS)

    def command(self, name, arguments, files, environment):
        if name not in ('publish', 'boards'):
            return self.refused('unknown-command', f"unknown command '{name}'", USAGE_ERROR)
        values, positional, unknown = options_of(arguments, ('--key', '--board', '--base'))
        if unknown is not None:
            return self.refused('unknown-option', f"{name} does not take '{unknown}'", USAGE_ERROR)
        key = values.get('--key') or environment.get('BOARDCTL_KEY')
        if not key:
            return self.refused('no-key', 'no key: pass --key KEY or set BOARDCTL_KEY', USAGE_ERROR)
        if hashlib.sha256(key.encode()).hexdigest() != self.key_sha256:
            return self.refused('wrong-key', 'the board refused the key (401)', REFUSED)
        if name == 'boards':
            return self.said('boards', ''.join(f'{board}  revision {revision}\n' for board, revision in self.revisions.items()), {})
        if not positional:
            return self.refused('no-directory', 'nothing to publish: name the directory that holds the built sheets (boardctl publish DIR)', USAGE_ERROR)
        directory = positional[0].rstrip('/')
        sheets = [path for path in files if path.startswith(directory + '/') and path.endswith('.md') and not path.endswith('/index.md')]
        if not sheets:
            return self.refused('no-sheets', f'no sheets in {directory} (*.md)', USAGE_ERROR)
        if '--board' not in values:
            return self.refused('no-board', f"this key writes to more than one board: pass --board ({', '.join(self.revisions)})", USAGE_ERROR)
        board = values['--board']
        if board not in self.revisions:
            return self.refused('unknown-board', f"no board '{board}'", USAGE_ERROR)
        if values.get('--base') != str(self.revisions[board]):
            return self.refused('no-base', f'board {board} is at revision {self.revisions[board]}: pass --base {self.revisions[board]} to publish on top of it', USAGE_ERROR)
        self.revisions[board] += 1
        index = ' and the index' if f'{directory}/index.md' in files else ''
        return self.said(f'published-{board}', f'published {len(sheets)} sheets{index} to {board}: revision {self.revisions[board]}\n', {})
