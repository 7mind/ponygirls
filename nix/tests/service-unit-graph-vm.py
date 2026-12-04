# Behavioral-Active / Blackbox-GoodCommunication: real systemd public lifecycle.
# Specified matrix. Synthetic app CLIs are explicit; PG, module units/configs,
# role authentication and switch-to-configuration are real inside one owned VM.
# Manual stop/start is deliberately distinguished from restart: stop leaves apps
# down; starting the provider alone must not resurrect them; explicitly starting
# selected consumers restores their own chains.
import json,shlex,time

APPS=['chronicle.service','haystack.service','manure.service']
PROVIDER='postgresql.service'
DATABASES=['ponygirls-database-'+s+'.service' for s in ['chronicle','haystack','manure']]
MIGRATIONS=['chronicle-migrate.service','haystack-setup.service','manure-migrate.service']
UNITS=[PROVIDER]+DATABASES+MIGRATIONS+APPS
# A guard, not a subject of this check: how long the owned VM may take to come up before the matrix starts. On a host
# without KVM the VM is emulated. Measured there: in a passing run of 2026-11-30 the guest's shell answered after 62 s
# and multi-user.target was reached 110 s into this wait; in a run beside other builds on 2026-12-01 (host load 42
# rising to 99) the shell answered after 98 s and the bound of 120 s that stood here expired with postgresql.service
# still starting and no case executed. The deadlines inside the guest (the provider's initdb among them) and the
# cases' own bounds are as they were, so the check still needs a host that is not busy.
BOOTSTRAP_TIMEOUT=600

def snapshot():
    return json.loads(server.succeed('/etc/unit-graph/snapshot '+' '.join(UNITS)))
def wait(predicate,description,seconds=60):
    deadline=time.monotonic()+seconds
    while time.monotonic()<deadline:
        state=snapshot()
        if predicate(state):return state
        time.sleep(0.25)
    raise AssertionError(description)
def ready_chains(apps,databases):
    required=[PROVIDER]+databases+[m for a,m in zip(APPS,MIGRATIONS) if a in apps]+apps
    def valid(s):
        return all(s[u]['ActiveState']=='active' for u in required) and all(s[u]['InvocationID'] in s[u]['adapterStartedInvocations'] for u in required if u in APPS+MIGRATIONS)
    return wait(valid,'actual generated units/adapter readiness did not recover')
def ready(apps=APPS):
    return ready_chains(apps,DATABASES)
def stable(before,after,units):
    for unit in units:
        for field in ['MainPID','ExecMainStartTimestampMonotonic','InvocationID','startCount']:
            assert before[unit][field]==after[unit][field],(unit,field,before[unit][field],after[unit][field])
def probes(apps=APPS):
    before=snapshot()
    intended={u:before[u]['InvocationID'] for u in apps}
    assert all(before[u]['ActiveState']=='active' and intended[u] for u in apps)
    server.succeed('systemctl kill --kill-whom=main --signal=USR1 '+' '.join(apps))
    return wait(lambda s:all(s[u]['ActiveState']=='active' and s[u]['InvocationID']==intended[u] and s[u]['probeSuccessByInvocation'].get(intended[u],0)>before[u]['probeSuccessByInvocation'].get(intended[u],0) for u in apps),'no fresh SQL success from the active intended invocation')
def restore():
    current=server.succeed('readlink -f /run/current-system').strip()
    if current!=base:server.succeed(base+'/bin/switch-to-configuration test')
    server.succeed('systemctl start '+PROVIDER)
    server.succeed('systemctl start '+' '.join(APPS))
    ready()
def case(name,body):
    try:body({'before':ready()});restore()
    except Exception as error:raise AssertionError('unit graph case failed: '+name) from error
    print('UNIT_GRAPH_MILESTONE '+name,flush=True)

def bootstrap():
    global base
    print('UNIT_GRAPH_BOOTSTRAP_PHASE launch-owned-VM',flush=True)
    start_all()
    try:
        print('UNIT_GRAPH_BOOTSTRAP_PHASE wait-multi-user-bounded-%ds'%BOOTSTRAP_TIMEOUT,flush=True)
        server.wait_for_unit('multi-user.target',timeout=BOOTSTRAP_TIMEOUT)
        base=server.succeed('readlink -f /run/current-system').strip()
        initial=snapshot()
        print('UNIT_GRAPH_BOOTSTRAP_STATE '+json.dumps(initial,sort_keys=True),flush=True)
        assert not any(initial[u]['ActiveState']=='failed' for u in DATABASES+MIGRATIONS),'database/readiness/migration bootstrap failed'
        ready();probes()
    except Exception:
        try:print('UNIT_GRAPH_BOOTSTRAP_FAILURE_STATE '+json.dumps(snapshot(),sort_keys=True),flush=True)
        except Exception:print('UNIT_GRAPH_BOOTSTRAP_FAILURE_STATE unavailable',flush=True)
        raise

PLANS=[]

def own_restart(item):
    server.succeed('systemctl restart haystack.service');after=ready();probes()
    stable(item['before'],after,[PROVIDER]+DATABASES+MIGRATIONS+['chronicle.service','manure.service'])
    assert after['haystack.service']['MainPID']!=item['before']['haystack.service']['MainPID']
    assert after['haystack.service']['startCount']>item['before']['haystack.service']['startCount']
PLANS.append(('own-app-restart-leaves-provider-other-apps-and-migrations-stable',own_restart))

def provider_restart(item):
    server.succeed('systemctl restart '+PROVIDER);after=ready();probes()
    assert after[PROVIDER]['MainPID']!=item['before'][PROVIDER]['MainPID']
PLANS.append(('explicit-provider-restart-recovers-previously-active-complete-chain',provider_restart))

def capture_restart_cursor():
    return json.loads(server.succeed('/etc/unit-graph/restart-evidence capture --scope system'))
def automatic_restarts_since(reference):
    return json.loads(server.succeed('/etc/unit-graph/restart-evidence after --scope system --unit '+PROVIDER+' --cursor '+shlex.quote(reference['cursor'])+' --boot '+shlex.quote(reference['bootId'])))

def crash(item):
    reference=capture_restart_cursor()
    server.succeed('systemctl kill --kill-whom=main --signal=KILL '+PROVIDER)
    after=wait(lambda s:s[PROVIDER]['ActiveState']=='active' and s[PROVIDER]['MainPID'] not in [0,item['before'][PROVIDER]['MainPID']],'provider did not actually auto-restart')
    ready();probes()
    after=snapshot()
    evidence=automatic_restarts_since(reference)
    assert evidence['count']>0,'no fresh exact-unit same-boot automatic-restart event after fault boundary'
    assert after[PROVIDER]['InvocationID']!=item['before'][PROVIDER]['InvocationID']
    assert after[PROVIDER]['startCount']>item['before'][PROVIDER]['startCount']
PLANS.append(('provider-crash-autorestart-bounded-unit-and-real-role-reconnection',crash))

def inactive_consumer(item):
    server.succeed('systemctl stop manure.service')
    server.succeed('systemctl restart '+PROVIDER)
    after=ready(['chronicle.service','haystack.service']);probes(['chronicle.service','haystack.service'])
    assert after['manure.service']['ActiveState']=='inactive'
PLANS.append(('intentionally-stopped-consumer-is-not-resurrected-by-provider-restart',inactive_consumer))

def manual(item):
    server.succeed('systemctl stop '+PROVIDER)
    wait(lambda s:all(s[u]['ActiveState']=='inactive' for u in UNITS),'manual provider stop did not stop complete required chain')
    server.succeed('systemctl start '+PROVIDER)
    wait(lambda s:s[PROVIDER]['ActiveState']=='active','manual provider start failed')
    assert all(snapshot()[u]['ActiveState']=='inactive' for u in APPS)
    server.succeed('systemctl start chronicle.service haystack.service')
    ready_chains(APPS[:2],DATABASES[:2]);probes(APPS[:2])
    assert all(snapshot()[u]['ActiveState']=='inactive' for u in [APPS[2],MIGRATIONS[2],DATABASES[2]])
PLANS.append(('manual-stop-start-policy-explicit-selected-app-recovery',manual))

def migration(item):
    server.succeed('systemctl restart haystack-setup.service');after=ready();probes()
    stable(item['before'],after,[PROVIDER]+DATABASES+['chronicle.service','manure.service','chronicle-migrate.service','manure-migrate.service'])
PLANS.append(('own-migration-restart-leaves-provider-and-unrelated-consumers-stable',migration))

def package(item):
    server.succeed(base+'/specialisation/app-package/bin/switch-to-configuration test')
    after=ready();probes()
    stable(item['before'],after,[PROVIDER]+DATABASES+['chronicle.service','manure.service','chronicle-migrate.service','manure-migrate.service'])
    assert after['haystack.service']['startCount']>item['before']['haystack.service']['startCount']
    assert after['haystack-setup.service']['startCount']>item['before']['haystack-setup.service']['startCount']
    assert after['haystack.service']['adapterTags'][-1]=='alternate'
PLANS.append(('actual-package-switch-restarts-only-own-app-and-migration',package))

def disabled(item):
    server.succeed(base+'/specialisation/disabled-consumer/bin/switch-to-configuration test')
    after=ready(['chronicle.service','haystack.service'])
    stable(item['before'],after,[PROVIDER]+DATABASES+['chronicle.service','haystack.service','chronicle-migrate.service','haystack-setup.service'])
    assert after['manure.service']['ActiveState']=='inactive'
    assert after['manure-migrate.service']['ActiveState']=='inactive'
    server.succeed('systemctl restart '+PROVIDER)
    after=ready(['chronicle.service','haystack.service']);probes(['chronicle.service','haystack.service'])
    assert after['manure.service']['ActiveState']=='inactive' and after['manure-migrate.service']['ActiveState']=='inactive'
PLANS.append(('actual-disabled-module-preserves-provider-db-and-others-stays-disabled-after-restart',disabled))

bootstrap()
for plan in PLANS:case(*plan)
