import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'

export class ArchiveRequest implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _archived: boolean;

    constructor(room: string, archived: boolean) {
        this._room = room
        this._archived = archived
    }

    public get room(): string {
        return this._room;
    }
    public get archived(): boolean {
        return this._archived;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            archived: this._archived
        };
    }

    public with(overrides: {room?: string; archived?: boolean}): ArchiveRequest {
        return new ArchiveRequest(
            'room' in overrides ? overrides.room! : this._room,
            'archived' in overrides ? overrides.archived! : this._archived
        );
    }

    public static fromPlain(obj: {room: string; archived: boolean}): ArchiveRequest {
        return new ArchiveRequest(
            obj.room,
            obj.archived
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return ArchiveRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return ArchiveRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#ArchiveRequest'
    public baboonTypeIdentifier() {
        return ArchiveRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return ArchiveRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return ArchiveRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return ArchiveRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): ArchiveRequest_JsonCodec {
        return ArchiveRequest_JsonCodec.instance
    }
}

export class ArchiveRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveRequest): unknown {
        if (this !== ArchiveRequest_JsonCodec.lazyInstance.value) {
          return ArchiveRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "archived": value.archived,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveRequest {
        if (this !== ArchiveRequest_JsonCodec .lazyInstance.value) {
            return ArchiveRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ArchiveRequest (
            obj["room"] as string,
            obj["archived"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return ArchiveRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return ArchiveRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#ArchiveRequest'
    public baboonTypeIdentifier() {
        return ArchiveRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveRequest_JsonCodec())
    public static get instance(): ArchiveRequest_JsonCodec {
        return ArchiveRequest_JsonCodec.lazyInstance.value
    }
}