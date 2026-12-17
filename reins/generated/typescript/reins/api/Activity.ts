import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'

export class Activity implements BaboonGeneratedLatest {
    private readonly _kind: string;
    private readonly _text: string;
    private readonly _at: string;

    constructor(kind: string, text: string, at: string) {
        this._kind = kind
        this._text = text
        this._at = at
    }

    public get kind(): string {
        return this._kind;
    }
    public get text(): string {
        return this._text;
    }
    public get at(): string {
        return this._at;
    }

    public toJSON(): Record<string, unknown> {
        return {
            kind: this._kind,
            text: this._text,
            at: this._at
        };
    }

    public with(overrides: {kind?: string; text?: string; at?: string}): Activity {
        return new Activity(
            'kind' in overrides ? overrides.kind! : this._kind,
            'text' in overrides ? overrides.text! : this._text,
            'at' in overrides ? overrides.at! : this._at
        );
    }

    public static fromPlain(obj: {kind: string; text: string; at: string}): Activity {
        return new Activity(
            obj.kind,
            obj.text,
            obj.at
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Activity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Activity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Activity'
    public baboonTypeIdentifier() {
        return Activity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Activity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Activity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Activity.BaboonMinReaderVersions
    }
    public static jsonCodec(): Activity_JsonCodec {
        return Activity_JsonCodec.instance
    }
}

export class Activity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Activity): unknown {
        if (this !== Activity_JsonCodec.lazyInstance.value) {
          return Activity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "kind": value.kind,
            "text": value.text,
            "at": value.at,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Activity {
        if (this !== Activity_JsonCodec .lazyInstance.value) {
            return Activity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Activity (
            obj["kind"] as string,
            obj["text"] as string,
            obj["at"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Activity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Activity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Activity'
    public baboonTypeIdentifier() {
        return Activity_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Activity_JsonCodec())
    public static get instance(): Activity_JsonCodec {
        return Activity_JsonCodec.lazyInstance.value
    }
}