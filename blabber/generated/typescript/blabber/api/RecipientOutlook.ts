import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Outlook, Outlook_JsonCodec, Outlook_UEBACodec} from './Outlook.js'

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

    public static readonly BaboonDomainVersion = '0.2.0'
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
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return RecipientOutlook.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return RecipientOutlook.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return RecipientOutlook.BaboonMinReaderVersions
    }
    public static jsonCodec(): RecipientOutlook_JsonCodec {
        return RecipientOutlook_JsonCodec.instance
    }
    public static binCodec(): RecipientOutlook_UEBACodec {
        return RecipientOutlook_UEBACodec.instance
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

    public static readonly BaboonDomainVersion = '0.2.0'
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

export class RecipientOutlook_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RecipientOutlook, writer: BaboonBinWriter): void {
        if (this !== RecipientOutlook_UEBACodec.lazyInstance.value) {
            RecipientOutlook_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.handle);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Outlook_UEBACodec.instance.encode(ctx, value.outlook, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.handle);
            Outlook_UEBACodec.instance.encode(ctx, value.outlook, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RecipientOutlook {
        if (this !== RecipientOutlook_UEBACodec .lazyInstance.value) {
            return RecipientOutlook_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const handle = BinTools.readString(reader);
        const outlook = Outlook_UEBACodec.instance.decode(ctx, reader);
        return new RecipientOutlook(
            handle,
            outlook,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RecipientOutlook_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RecipientOutlook_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RecipientOutlook'
    public baboonTypeIdentifier() {
        return RecipientOutlook_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RecipientOutlook_UEBACodec())
    public static get instance(): RecipientOutlook_UEBACodec {
        return RecipientOutlook_UEBACodec.lazyInstance.value
    }
}