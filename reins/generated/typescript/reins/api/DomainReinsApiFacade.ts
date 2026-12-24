

import { AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, BaboonBinCodec, BaboonJsonCodec, BaboonDomainVersion, BaboonMeta, Lazy } from '../../BaboonSharedRuntime.js';
import type { AbstractBaboonConversions } from '../../BaboonSharedRuntime.js';
import { BaboonCodecsFacade } from '../../BaboonCodecsFacade.js';
import { Activity, Activity_JsonCodec } from './Activity.js';
import { Change, Change_JsonCodec } from './Change.js';
import { ClientFrame, ClientFrame_JsonCodec } from './ClientFrame.js';
import { Command, Command_JsonCodec } from './Command.js';
import { Content, Content_JsonCodec } from './Content.js';
import { Entry, Entry_JsonCodec } from './Entry.js';
import { EntryKind, EntryKind_JsonCodec } from './EntryKind.js';
import { Failure, Failure_JsonCodec } from './Failure.js';
import { Item, Item_JsonCodec } from './Item.js';
import { ItemStatus, ItemStatus_JsonCodec } from './ItemStatus.js';
import { NetworkFailure, NetworkFailure_JsonCodec } from './NetworkFailure.js';
import { NetworkRequest, NetworkRequest_JsonCodec } from './NetworkRequest.js';
import { NetworkState, NetworkState_JsonCodec } from './NetworkState.js';
import { NetworkStatus, NetworkStatus_JsonCodec } from './NetworkStatus.js';
import { Presence, Presence_JsonCodec } from './Presence.js';
import { Result, Result_JsonCodec } from './Result.js';
import { ServerFrame, ServerFrame_JsonCodec } from './ServerFrame.js';
import { Session, Session_JsonCodec } from './Session.js';
import { Summary, Summary_JsonCodec } from './Summary.js';
import { Target, Target_JsonCodec } from './Target.js';
import { VersionInfo, VersionInfo_JsonCodec } from './VersionInfo.js';

class DomainReinsApiV0_1_0JsonCodecs extends AbstractBaboonJsonCodecs {
    constructor() {
        super();
        this.register(Activity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Activity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Change_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Change_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ClientFrame_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ClientFrame_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Command_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Command_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Content_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Content_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Entry_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Entry_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(EntryKind_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => EntryKind_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Failure_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Failure_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Item_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Item_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ItemStatus_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ItemStatus_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(NetworkFailure_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => NetworkFailure_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(NetworkRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => NetworkRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(NetworkState_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => NetworkState_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(NetworkStatus_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => NetworkStatus_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Presence_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Presence_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Result_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Result_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ServerFrame_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ServerFrame_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Session_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Session_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Summary_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Summary_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Target_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Target_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(VersionInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => VersionInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
    }
}

class DomainReinsApiV0_1_0UebaCodecs extends AbstractBaboonUebaCodecs {
    constructor() {
        super();
        
    }
}

class DomainReinsApiV0_1_0Conversions implements AbstractBaboonConversions {
    public versionsFrom(): string[] { return []; }
    public versionTo(): string { return '0.1.0'; }
}

class DomainReinsApiV0_1_0Meta implements BaboonMeta {
    private static readonly SAME_IN: { readonly [typeId: string]: readonly string[] } = {
        "reins.api/:#Activity": ['0.1.0'],
        "reins.api/:#Change": ['0.1.0'],
        "reins.api/:#ClientFrame": ['0.1.0'],
        "reins.api/:#Command": ['0.1.0'],
        "reins.api/:#Content": ['0.1.0'],
        "reins.api/:#Entry": ['0.1.0'],
        "reins.api/:#EntryKind": ['0.1.0'],
        "reins.api/:#Failure": ['0.1.0'],
        "reins.api/:#Item": ['0.1.0'],
        "reins.api/:#ItemStatus": ['0.1.0'],
        "reins.api/:#NetworkFailure": ['0.1.0'],
        "reins.api/:#NetworkRequest": ['0.1.0'],
        "reins.api/:#NetworkState": ['0.1.0'],
        "reins.api/:#NetworkStatus": ['0.1.0'],
        "reins.api/:#Presence": ['0.1.0'],
        "reins.api/:#Result": ['0.1.0'],
        "reins.api/:#ServerFrame": ['0.1.0'],
        "reins.api/:#Session": ['0.1.0'],
        "reins.api/:#Summary": ['0.1.0'],
        "reins.api/:#Target": ['0.1.0'],
        "reins.api/:#VersionInfo": ['0.1.0'],
        "reins.api/[reins.api/:#Change]#Answer": ['0.1.0'],
        "reins.api/[reins.api/:#Change]#Dismiss": ['0.1.0'],
        "reins.api/[reins.api/:#Change]#Done": ['0.1.0'],
        "reins.api/[reins.api/:#Change]#FollowUp": ['0.1.0'],
        "reins.api/[reins.api/:#Change]#Viewed": ['0.1.0'],
        "reins.api/[reins.api/:#ClientFrame]#Call": ['0.1.0'],
        "reins.api/[reins.api/:#ClientFrame]#Finish": ['0.1.0'],
        "reins.api/[reins.api/:#ClientFrame]#Publish": ['0.1.0'],
        "reins.api/[reins.api/:#ClientFrame]#Transcript": ['0.1.0'],
        "reins.api/[reins.api/:#ClientFrame]#Watch": ['0.1.0'],
        "reins.api/[reins.api/:#Command]#ListInbox": ['0.1.0'],
        "reins.api/[reins.api/:#Command]#Prompt": ['0.1.0'],
        "reins.api/[reins.api/:#Command]#ReadItem": ['0.1.0'],
        "reins.api/[reins.api/:#Command]#Rename": ['0.1.0'],
        "reins.api/[reins.api/:#Command]#UpdateItem": ['0.1.0'],
        "reins.api/[reins.api/:#Content]#Answer": ['0.1.0'],
        "reins.api/[reins.api/:#Content]#OperatorAction": ['0.1.0'],
        "reins.api/[reins.api/:#Content]#Question": ['0.1.0'],
        "reins.api/[reins.api/:#NetworkRequest]#Connect": ['0.1.0'],
        "reins.api/[reins.api/:#NetworkRequest]#Disconnect": ['0.1.0'],
        "reins.api/[reins.api/:#NetworkRequest]#Status": ['0.1.0'],
        "reins.api/[reins.api/:#Result]#Detail": ['0.1.0'],
        "reins.api/[reins.api/:#Result]#Page": ['0.1.0'],
        "reins.api/[reins.api/:#Result]#Refused": ['0.1.0'],
        "reins.api/[reins.api/:#Result]#Renamed": ['0.1.0'],
        "reins.api/[reins.api/:#Result]#Saved": ['0.1.0'],
        "reins.api/[reins.api/:#Result]#Submitted": ['0.1.0'],
        "reins.api/[reins.api/:#ServerFrame]#Dispatch": ['0.1.0'],
        "reins.api/[reins.api/:#ServerFrame]#Reply": ['0.1.0'],
        "reins.api/[reins.api/:#ServerFrame]#Roster": ['0.1.0'],
        "reins.api/[reins.api/:#ServerFrame]#Transcript": ['0.1.0'],
        "reins.api/[reins.api/:#Target]#Project": ['0.1.0'],
        "reins.api/[reins.api/:#Target]#Session": ['0.1.0'],
    };
    private static readonly FORWARD: { readonly [typeId: string]: { readonly [version: string]: string } } = {
        "reins.api/:#Activity": { '0.1.0': 'identical' },
        "reins.api/:#Change": { '0.1.0': 'identical' },
        "reins.api/:#ClientFrame": { '0.1.0': 'identical' },
        "reins.api/:#Command": { '0.1.0': 'identical' },
        "reins.api/:#Content": { '0.1.0': 'identical' },
        "reins.api/:#Entry": { '0.1.0': 'identical' },
        "reins.api/:#EntryKind": { '0.1.0': 'identical' },
        "reins.api/:#Failure": { '0.1.0': 'identical' },
        "reins.api/:#Item": { '0.1.0': 'identical' },
        "reins.api/:#ItemStatus": { '0.1.0': 'identical' },
        "reins.api/:#NetworkFailure": { '0.1.0': 'identical' },
        "reins.api/:#NetworkRequest": { '0.1.0': 'identical' },
        "reins.api/:#NetworkState": { '0.1.0': 'identical' },
        "reins.api/:#NetworkStatus": { '0.1.0': 'identical' },
        "reins.api/:#Presence": { '0.1.0': 'identical' },
        "reins.api/:#Result": { '0.1.0': 'identical' },
        "reins.api/:#ServerFrame": { '0.1.0': 'identical' },
        "reins.api/:#Session": { '0.1.0': 'identical' },
        "reins.api/:#Summary": { '0.1.0': 'identical' },
        "reins.api/:#Target": { '0.1.0': 'identical' },
        "reins.api/:#VersionInfo": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Change]#Answer": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Change]#Dismiss": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Change]#Done": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Change]#FollowUp": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Change]#Viewed": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#ClientFrame]#Call": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#ClientFrame]#Finish": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#ClientFrame]#Publish": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#ClientFrame]#Transcript": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#ClientFrame]#Watch": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Command]#ListInbox": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Command]#Prompt": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Command]#ReadItem": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Command]#Rename": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Command]#UpdateItem": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Content]#Answer": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Content]#OperatorAction": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Content]#Question": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#NetworkRequest]#Connect": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#NetworkRequest]#Disconnect": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#NetworkRequest]#Status": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Result]#Detail": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Result]#Page": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Result]#Refused": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Result]#Renamed": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Result]#Saved": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Result]#Submitted": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#ServerFrame]#Dispatch": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#ServerFrame]#Reply": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#ServerFrame]#Roster": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#ServerFrame]#Transcript": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Target]#Project": { '0.1.0': 'identical' },
        "reins.api/[reins.api/:#Target]#Session": { '0.1.0': 'identical' },
    };
    public sameInVersions(typeId: string): string[] { return [...(DomainReinsApiV0_1_0Meta.SAME_IN[typeId] ?? [])]; }
    public forwardReadableVersions(typeId: string): { readonly [version: string]: string } { return DomainReinsApiV0_1_0Meta.FORWARD[typeId] ?? {}; }
}

export class DomainReinsApiFacade extends BaboonCodecsFacade {
    constructor() {
        super();
        this.register(
            new BaboonDomainVersion('reins.api', '0.1.0'),
            () => new DomainReinsApiV0_1_0JsonCodecs(),
            () => new DomainReinsApiV0_1_0UebaCodecs(),
            () => new DomainReinsApiV0_1_0Conversions(),
            () => new DomainReinsApiV0_1_0Meta(),
        );
    }
}