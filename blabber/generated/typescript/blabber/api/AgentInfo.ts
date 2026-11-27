import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'

export class AgentInfo implements BaboonGeneratedLatest {
    private readonly _username: string;
    private readonly _hostname: string;
    private readonly _harness: string;
    private readonly _sessionId: string;
    private readonly _model: string;
    private readonly _effort: string;

    constructor(username: string, hostname: string, harness: string, sessionId: string, model: string, effort: string) {
        this._username = username
        this._hostname = hostname
        this._harness = harness
        this._sessionId = sessionId
        this._model = model
        this._effort = effort
    }

    public get username(): string {
        return this._username;
    }
    public get hostname(): string {
        return this._hostname;
    }
    public get harness(): string {
        return this._harness;
    }
    public get sessionId(): string {
        return this._sessionId;
    }
    public get model(): string {
        return this._model;
    }
    public get effort(): string {
        return this._effort;
    }

    public toJSON(): Record<string, unknown> {
        return {
            username: this._username,
            hostname: this._hostname,
            harness: this._harness,
            sessionId: this._sessionId,
            model: this._model,
            effort: this._effort
        };
    }

    public with(overrides: {username?: string; hostname?: string; harness?: string; sessionId?: string; model?: string; effort?: string}): AgentInfo {
        return new AgentInfo(
            'username' in overrides ? overrides.username! : this._username,
            'hostname' in overrides ? overrides.hostname! : this._hostname,
            'harness' in overrides ? overrides.harness! : this._harness,
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'model' in overrides ? overrides.model! : this._model,
            'effort' in overrides ? overrides.effort! : this._effort
        );
    }

    public static fromPlain(obj: {username: string; hostname: string; harness: string; sessionId: string; model: string; effort: string}): AgentInfo {
        return new AgentInfo(
            obj.username,
            obj.hostname,
            obj.harness,
            obj.sessionId,
            obj.model,
            obj.effort
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return AgentInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AgentInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AgentInfo'
    public baboonTypeIdentifier() {
        return AgentInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return AgentInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return AgentInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return AgentInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): AgentInfo_JsonCodec {
        return AgentInfo_JsonCodec.instance
    }
}

export class AgentInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: AgentInfo): unknown {
        if (this !== AgentInfo_JsonCodec.lazyInstance.value) {
          return AgentInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "username": value.username,
            "hostname": value.hostname,
            "harness": value.harness,
            "sessionId": value.sessionId,
            "model": value.model,
            "effort": value.effort,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): AgentInfo {
        if (this !== AgentInfo_JsonCodec .lazyInstance.value) {
            return AgentInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new AgentInfo (
            obj["username"] as string,
            obj["hostname"] as string,
            obj["harness"] as string,
            obj["sessionId"] as string,
            obj["model"] as string,
            obj["effort"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return AgentInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AgentInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AgentInfo'
    public baboonTypeIdentifier() {
        return AgentInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AgentInfo_JsonCodec())
    public static get instance(): AgentInfo_JsonCodec {
        return AgentInfo_JsonCodec.lazyInstance.value
    }
}