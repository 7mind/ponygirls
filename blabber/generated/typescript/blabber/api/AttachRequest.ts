import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {Accept, Accept_JsonCodec} from './Accept.js'

export class AttachRequest implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _sessionKey: string;
    private readonly _harness: string;
    private readonly _nick: string;
    private readonly _about: string;
    private readonly _accept: Accept;
    private readonly _topic: string | undefined;

    constructor(room: string, sessionKey: string, harness: string, nick: string, about: string, accept: Accept, topic: string | undefined) {
        this._room = room
        this._sessionKey = sessionKey
        this._harness = harness
        this._nick = nick
        this._about = about
        this._accept = accept
        this._topic = topic
    }

    public get room(): string {
        return this._room;
    }
    public get sessionKey(): string {
        return this._sessionKey;
    }
    public get harness(): string {
        return this._harness;
    }
    public get nick(): string {
        return this._nick;
    }
    public get about(): string {
        return this._about;
    }
    public get accept(): Accept {
        return this._accept;
    }
    public get topic(): string | undefined {
        return this._topic;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            sessionKey: this._sessionKey,
            harness: this._harness,
            nick: this._nick,
            about: this._about,
            accept: this._accept,
            topic: this._topic !== undefined ? this._topic : undefined
        };
    }

    public with(overrides: {room?: string; sessionKey?: string; harness?: string; nick?: string; about?: string; accept?: Accept; topic?: string | undefined}): AttachRequest {
        return new AttachRequest(
            'room' in overrides ? overrides.room! : this._room,
            'sessionKey' in overrides ? overrides.sessionKey! : this._sessionKey,
            'harness' in overrides ? overrides.harness! : this._harness,
            'nick' in overrides ? overrides.nick! : this._nick,
            'about' in overrides ? overrides.about! : this._about,
            'accept' in overrides ? overrides.accept! : this._accept,
            'topic' in overrides ? overrides.topic! : this._topic
        );
    }

    public static fromPlain(obj: {room: string; sessionKey: string; harness: string; nick: string; about: string; accept: Accept; topic: string | undefined}): AttachRequest {
        return new AttachRequest(
            obj.room,
            obj.sessionKey,
            obj.harness,
            obj.nick,
            obj.about,
            obj.accept,
            obj.topic
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return AttachRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AttachRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AttachRequest'
    public baboonTypeIdentifier() {
        return AttachRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return AttachRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return AttachRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return AttachRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): AttachRequest_JsonCodec {
        return AttachRequest_JsonCodec.instance
    }
}

export class AttachRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: AttachRequest): unknown {
        if (this !== AttachRequest_JsonCodec.lazyInstance.value) {
          return AttachRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "sessionKey": value.sessionKey,
            "harness": value.harness,
            "nick": value.nick,
            "about": value.about,
            "accept": Accept_JsonCodec.instance.encode(BaboonCodecContext.Default, value.accept),
            "topic": value.topic === undefined ? null : value.topic,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): AttachRequest {
        if (this !== AttachRequest_JsonCodec .lazyInstance.value) {
            return AttachRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new AttachRequest (
            obj["room"] as string,
            obj["sessionKey"] as string,
            obj["harness"] as string,
            obj["nick"] as string,
            obj["about"] as string,
            Accept_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["accept"]),
            obj["topic"] === undefined || obj["topic"] === null ? undefined : obj["topic"] === undefined || obj["topic"] === null ? undefined : obj["topic"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return AttachRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AttachRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AttachRequest'
    public baboonTypeIdentifier() {
        return AttachRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AttachRequest_JsonCodec())
    public static get instance(): AttachRequest_JsonCodec {
        return AttachRequest_JsonCodec.lazyInstance.value
    }
}