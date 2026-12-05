import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'

export class FindDescription implements BaboonGeneratedLatest {
    private readonly _text: string;
    private readonly _cut: boolean;

    constructor(text: string, cut: boolean) {
        this._text = text
        this._cut = cut
    }

    public get text(): string {
        return this._text;
    }
    public get cut(): boolean {
        return this._cut;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            cut: this._cut
        };
    }

    public with(overrides: {text?: string; cut?: boolean}): FindDescription {
        return new FindDescription(
            'text' in overrides ? overrides.text! : this._text,
            'cut' in overrides ? overrides.cut! : this._cut
        );
    }

    public static fromPlain(obj: {text: string; cut: boolean}): FindDescription {
        return new FindDescription(
            obj.text,
            obj.cut
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindDescription.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindDescription.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindDescription'
    public baboonTypeIdentifier() {
        return FindDescription.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return FindDescription.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return FindDescription.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return FindDescription.BaboonMinReaderVersions
    }
    public static jsonCodec(): FindDescription_JsonCodec {
        return FindDescription_JsonCodec.instance
    }
}

export class FindDescription_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: FindDescription): unknown {
        if (this !== FindDescription_JsonCodec.lazyInstance.value) {
          return FindDescription_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "cut": value.cut,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): FindDescription {
        if (this !== FindDescription_JsonCodec .lazyInstance.value) {
            return FindDescription_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new FindDescription (
            obj["text"] as string,
            obj["cut"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindDescription_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindDescription_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindDescription'
    public baboonTypeIdentifier() {
        return FindDescription_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindDescription_JsonCodec())
    public static get instance(): FindDescription_JsonCodec {
        return FindDescription_JsonCodec.lazyInstance.value
    }
}