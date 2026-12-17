import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'

export class Presence implements BaboonGeneratedLatest {
    private readonly _host: string;
    private readonly _projectKey: string;
    private readonly _project: string;
    private readonly _sessionId: string;
    private readonly _name: string;
    private readonly _busy: boolean;
    private readonly _busySince: string | undefined;
    private readonly _inbox: boolean;
    private readonly _prompts: boolean;
    private readonly _inboxVersion: string;

    constructor(host: string, projectKey: string, project: string, sessionId: string, name: string, busy: boolean, busySince: string | undefined, inbox: boolean, prompts: boolean, inboxVersion: string) {
        this._host = host
        this._projectKey = projectKey
        this._project = project
        this._sessionId = sessionId
        this._name = name
        this._busy = busy
        this._busySince = busySince
        this._inbox = inbox
        this._prompts = prompts
        this._inboxVersion = inboxVersion
    }

    public get host(): string {
        return this._host;
    }
    public get projectKey(): string {
        return this._projectKey;
    }
    public get project(): string {
        return this._project;
    }
    public get sessionId(): string {
        return this._sessionId;
    }
    public get name(): string {
        return this._name;
    }
    public get busy(): boolean {
        return this._busy;
    }
    public get busySince(): string | undefined {
        return this._busySince;
    }
    public get inbox(): boolean {
        return this._inbox;
    }
    public get prompts(): boolean {
        return this._prompts;
    }
    public get inboxVersion(): string {
        return this._inboxVersion;
    }

    public toJSON(): Record<string, unknown> {
        return {
            host: this._host,
            projectKey: this._projectKey,
            project: this._project,
            sessionId: this._sessionId,
            name: this._name,
            busy: this._busy,
            busySince: this._busySince !== undefined ? this._busySince : undefined,
            inbox: this._inbox,
            prompts: this._prompts,
            inboxVersion: this._inboxVersion
        };
    }

    public with(overrides: {host?: string; projectKey?: string; project?: string; sessionId?: string; name?: string; busy?: boolean; busySince?: string | undefined; inbox?: boolean; prompts?: boolean; inboxVersion?: string}): Presence {
        return new Presence(
            'host' in overrides ? overrides.host! : this._host,
            'projectKey' in overrides ? overrides.projectKey! : this._projectKey,
            'project' in overrides ? overrides.project! : this._project,
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'name' in overrides ? overrides.name! : this._name,
            'busy' in overrides ? overrides.busy! : this._busy,
            'busySince' in overrides ? overrides.busySince! : this._busySince,
            'inbox' in overrides ? overrides.inbox! : this._inbox,
            'prompts' in overrides ? overrides.prompts! : this._prompts,
            'inboxVersion' in overrides ? overrides.inboxVersion! : this._inboxVersion
        );
    }

    public static fromPlain(obj: {host: string; projectKey: string; project: string; sessionId: string; name: string; busy: boolean; busySince: string | undefined; inbox: boolean; prompts: boolean; inboxVersion: string}): Presence {
        return new Presence(
            obj.host,
            obj.projectKey,
            obj.project,
            obj.sessionId,
            obj.name,
            obj.busy,
            obj.busySince,
            obj.inbox,
            obj.prompts,
            obj.inboxVersion
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Presence.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Presence.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Presence'
    public baboonTypeIdentifier() {
        return Presence.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Presence.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Presence.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Presence.BaboonMinReaderVersions
    }
    public static jsonCodec(): Presence_JsonCodec {
        return Presence_JsonCodec.instance
    }
}

export class Presence_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Presence): unknown {
        if (this !== Presence_JsonCodec.lazyInstance.value) {
          return Presence_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "host": value.host,
            "projectKey": value.projectKey,
            "project": value.project,
            "sessionId": value.sessionId,
            "name": value.name,
            "busy": value.busy,
            "busySince": value.busySince === undefined ? null : value.busySince,
            "inbox": value.inbox,
            "prompts": value.prompts,
            "inboxVersion": value.inboxVersion,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Presence {
        if (this !== Presence_JsonCodec .lazyInstance.value) {
            return Presence_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Presence (
            obj["host"] as string,
            obj["projectKey"] as string,
            obj["project"] as string,
            obj["sessionId"] as string,
            obj["name"] as string,
            obj["busy"] as boolean,
            obj["busySince"] === undefined || obj["busySince"] === null ? undefined : obj["busySince"] === undefined || obj["busySince"] === null ? undefined : obj["busySince"] as string,
            obj["inbox"] as boolean,
            obj["prompts"] as boolean,
            obj["inboxVersion"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Presence_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Presence_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Presence'
    public baboonTypeIdentifier() {
        return Presence_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Presence_JsonCodec())
    public static get instance(): Presence_JsonCodec {
        return Presence_JsonCodec.lazyInstance.value
    }
}