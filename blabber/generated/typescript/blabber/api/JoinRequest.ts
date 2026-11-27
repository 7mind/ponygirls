import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'

export class JoinRequest implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _about: string;
    private readonly _topic: string | undefined;

    constructor(room: string, about: string, topic: string | undefined) {
        this._room = room
        this._about = about
        this._topic = topic
    }

    public get room(): string {
        return this._room;
    }
    public get about(): string {
        return this._about;
    }
    public get topic(): string | undefined {
        return this._topic;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            about: this._about,
            topic: this._topic !== undefined ? this._topic : undefined
        };
    }

    public with(overrides: {room?: string; about?: string; topic?: string | undefined}): JoinRequest {
        return new JoinRequest(
            'room' in overrides ? overrides.room! : this._room,
            'about' in overrides ? overrides.about! : this._about,
            'topic' in overrides ? overrides.topic! : this._topic
        );
    }

    public static fromPlain(obj: {room: string; about: string; topic: string | undefined}): JoinRequest {
        return new JoinRequest(
            obj.room,
            obj.about,
            obj.topic
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return JoinRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return JoinRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#JoinRequest'
    public baboonTypeIdentifier() {
        return JoinRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return JoinRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return JoinRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return JoinRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): JoinRequest_JsonCodec {
        return JoinRequest_JsonCodec.instance
    }
}

export class JoinRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: JoinRequest): unknown {
        if (this !== JoinRequest_JsonCodec.lazyInstance.value) {
          return JoinRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "about": value.about,
            "topic": value.topic === undefined ? null : value.topic,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): JoinRequest {
        if (this !== JoinRequest_JsonCodec .lazyInstance.value) {
            return JoinRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new JoinRequest (
            obj["room"] as string,
            obj["about"] as string,
            obj["topic"] === undefined || obj["topic"] === null ? undefined : obj["topic"] === undefined || obj["topic"] === null ? undefined : obj["topic"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return JoinRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return JoinRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#JoinRequest'
    public baboonTypeIdentifier() {
        return JoinRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JoinRequest_JsonCodec())
    public static get instance(): JoinRequest_JsonCodec {
        return JoinRequest_JsonCodec.lazyInstance.value
    }
}