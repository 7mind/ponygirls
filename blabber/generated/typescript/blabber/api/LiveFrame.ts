import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'

export class LiveFrame implements BaboonGeneratedLatest {
    private readonly _kind: string;
    private readonly _nonce: string | undefined;
    private readonly _clientTs: number | undefined;
    private readonly _serverTs: number | undefined;
    private readonly _room: string | undefined;
    private readonly _head: number | undefined;

    constructor(kind: string, nonce: string | undefined, clientTs: number | undefined, serverTs: number | undefined, room: string | undefined, head: number | undefined) {
        this._kind = kind
        this._nonce = nonce
        this._clientTs = clientTs
        this._serverTs = serverTs
        this._room = room
        this._head = head
    }

    public get kind(): string {
        return this._kind;
    }
    public get nonce(): string | undefined {
        return this._nonce;
    }
    public get clientTs(): number | undefined {
        return this._clientTs;
    }
    public get serverTs(): number | undefined {
        return this._serverTs;
    }
    public get room(): string | undefined {
        return this._room;
    }
    public get head(): number | undefined {
        return this._head;
    }

    public toJSON(): Record<string, unknown> {
        return {
            kind: this._kind,
            nonce: this._nonce !== undefined ? this._nonce : undefined,
            clientTs: this._clientTs !== undefined ? this._clientTs : undefined,
            serverTs: this._serverTs !== undefined ? this._serverTs : undefined,
            room: this._room !== undefined ? this._room : undefined,
            head: this._head !== undefined ? this._head : undefined
        };
    }

    public with(overrides: {kind?: string; nonce?: string | undefined; clientTs?: number | undefined; serverTs?: number | undefined; room?: string | undefined; head?: number | undefined}): LiveFrame {
        return new LiveFrame(
            'kind' in overrides ? overrides.kind! : this._kind,
            'nonce' in overrides ? overrides.nonce! : this._nonce,
            'clientTs' in overrides ? overrides.clientTs! : this._clientTs,
            'serverTs' in overrides ? overrides.serverTs! : this._serverTs,
            'room' in overrides ? overrides.room! : this._room,
            'head' in overrides ? overrides.head! : this._head
        );
    }

    public static fromPlain(obj: {kind: string; nonce: string | undefined; clientTs: number | undefined; serverTs: number | undefined; room: string | undefined; head: number | undefined}): LiveFrame {
        return new LiveFrame(
            obj.kind,
            obj.nonce,
            obj.clientTs,
            obj.serverTs,
            obj.room,
            obj.head
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return LiveFrame.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return LiveFrame.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#LiveFrame'
    public baboonTypeIdentifier() {
        return LiveFrame.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return LiveFrame.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return LiveFrame.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return LiveFrame.BaboonMinReaderVersions
    }
    public static jsonCodec(): LiveFrame_JsonCodec {
        return LiveFrame_JsonCodec.instance
    }
}

export class LiveFrame_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: LiveFrame): unknown {
        if (this !== LiveFrame_JsonCodec.lazyInstance.value) {
          return LiveFrame_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "kind": value.kind,
            "nonce": value.nonce === undefined ? null : value.nonce,
            "clientTs": value.clientTs === undefined ? null : value.clientTs,
            "serverTs": value.serverTs === undefined ? null : value.serverTs,
            "room": value.room === undefined ? null : value.room,
            "head": value.head === undefined ? null : value.head,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): LiveFrame {
        if (this !== LiveFrame_JsonCodec .lazyInstance.value) {
            return LiveFrame_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new LiveFrame (
            obj["kind"] as string,
            obj["nonce"] === undefined || obj["nonce"] === null ? undefined : obj["nonce"] === undefined || obj["nonce"] === null ? undefined : obj["nonce"] as string,
            obj["clientTs"] === undefined || obj["clientTs"] === null ? undefined : obj["clientTs"] === undefined || obj["clientTs"] === null ? undefined : obj["clientTs"] as number,
            obj["serverTs"] === undefined || obj["serverTs"] === null ? undefined : obj["serverTs"] === undefined || obj["serverTs"] === null ? undefined : obj["serverTs"] as number,
            obj["room"] === undefined || obj["room"] === null ? undefined : obj["room"] === undefined || obj["room"] === null ? undefined : obj["room"] as string,
            obj["head"] === undefined || obj["head"] === null ? undefined : obj["head"] === undefined || obj["head"] === null ? undefined : BaboonJsonDecode.i32(obj["head"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return LiveFrame_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return LiveFrame_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#LiveFrame'
    public baboonTypeIdentifier() {
        return LiveFrame_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new LiveFrame_JsonCodec())
    public static get instance(): LiveFrame_JsonCodec {
        return LiveFrame_JsonCodec.lazyInstance.value
    }
}