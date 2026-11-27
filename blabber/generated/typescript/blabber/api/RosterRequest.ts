import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'

export class RosterRequest implements BaboonGeneratedLatest {
    private readonly _room: string;

    constructor(room: string) {
        this._room = room
    }

    public get room(): string {
        return this._room;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room
        };
    }

    public with(overrides: {room?: string}): RosterRequest {
        return new RosterRequest(
            'room' in overrides ? overrides.room! : this._room
        );
    }

    public static fromPlain(obj: {room: string}): RosterRequest {
        return new RosterRequest(
            obj.room
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RosterRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RosterRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RosterRequest'
    public baboonTypeIdentifier() {
        return RosterRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return RosterRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return RosterRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return RosterRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): RosterRequest_JsonCodec {
        return RosterRequest_JsonCodec.instance
    }
}

export class RosterRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RosterRequest): unknown {
        if (this !== RosterRequest_JsonCodec.lazyInstance.value) {
          return RosterRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RosterRequest {
        if (this !== RosterRequest_JsonCodec .lazyInstance.value) {
            return RosterRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RosterRequest (
            obj["room"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RosterRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RosterRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RosterRequest'
    public baboonTypeIdentifier() {
        return RosterRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RosterRequest_JsonCodec())
    public static get instance(): RosterRequest_JsonCodec {
        return RosterRequest_JsonCodec.lazyInstance.value
    }
}