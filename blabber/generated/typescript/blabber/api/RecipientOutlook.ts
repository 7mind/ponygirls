import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {Outlook, Outlook_JsonCodec} from './Outlook.js'

export class RecipientOutlook implements BaboonGeneratedLatest {
    private readonly _handle: string;
    private readonly _outlook: Outlook;

    constructor(handle: string, outlook: Outlook) {
        this._handle = handle
        this._outlook = outlook
    }

    public get handle(): string {
        return this._handle;
    }
    public get outlook(): Outlook {
        return this._outlook;
    }

    public toJSON(): Record<string, unknown> {
        return {
            handle: this._handle,
            outlook: this._outlook
        };
    }

    public with(overrides: {handle?: string; outlook?: Outlook}): RecipientOutlook {
        return new RecipientOutlook(
            'handle' in overrides ? overrides.handle! : this._handle,
            'outlook' in overrides ? overrides.outlook! : this._outlook
        );
    }

    public static fromPlain(obj: {handle: string; outlook: Outlook}): RecipientOutlook {
        return new RecipientOutlook(
            obj.handle,
            obj.outlook
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RecipientOutlook.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RecipientOutlook.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RecipientOutlook'
    public baboonTypeIdentifier() {
        return RecipientOutlook.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return RecipientOutlook.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return RecipientOutlook.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return RecipientOutlook.BaboonMinReaderVersions
    }
    public static jsonCodec(): RecipientOutlook_JsonCodec {
        return RecipientOutlook_JsonCodec.instance
    }
}

export class RecipientOutlook_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RecipientOutlook): unknown {
        if (this !== RecipientOutlook_JsonCodec.lazyInstance.value) {
          return RecipientOutlook_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "handle": value.handle,
            "outlook": Outlook_JsonCodec.instance.encode(BaboonCodecContext.Default, value.outlook),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RecipientOutlook {
        if (this !== RecipientOutlook_JsonCodec .lazyInstance.value) {
            return RecipientOutlook_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RecipientOutlook (
            obj["handle"] as string,
            Outlook_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["outlook"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RecipientOutlook_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RecipientOutlook_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RecipientOutlook'
    public baboonTypeIdentifier() {
        return RecipientOutlook_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RecipientOutlook_JsonCodec())
    public static get instance(): RecipientOutlook_JsonCodec {
        return RecipientOutlook_JsonCodec.lazyInstance.value
    }
}