import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ScopeSummary, ScopeSummary_JsonCodec, ScopeSummary_UEBACodec} from './ScopeSummary.js'

export class ScopesResult implements BaboonGeneratedLatest {
    private readonly _items: Array<ScopeSummary>;

    constructor(items: Array<ScopeSummary>) {
        this._items = items
    }

    public get items(): Array<ScopeSummary> {
        return this._items;
    }

    public toJSON(): Record<string, unknown> {
        return {
            items: this._items
        };
    }

    public with(overrides: {items?: Array<ScopeSummary>}): ScopesResult {
        return new ScopesResult(
            'items' in overrides ? overrides.items! : this._items
        );
    }

    public static fromPlain(obj: {items: Array<ScopeSummary>}): ScopesResult {
        return new ScopesResult(
            obj.items
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ScopesResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ScopesResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ScopesResult'
    public baboonTypeIdentifier() {
        return ScopesResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ScopesResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ScopesResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ScopesResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ScopesResult_JsonCodec {
        return ScopesResult_JsonCodec.instance
    }
    public static binCodec(): ScopesResult_UEBACodec {
        return ScopesResult_UEBACodec.instance
    }
}

export class ScopesResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ScopesResult): unknown {
        if (this !== ScopesResult_JsonCodec.lazyInstance.value) {
          return ScopesResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "items": Array.from(value.items).map(item => ScopeSummary_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ScopesResult {
        if (this !== ScopesResult_JsonCodec .lazyInstance.value) {
            return ScopesResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ScopesResult (
            (obj["items"] as unknown[]).map(item => ScopeSummary_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ScopesResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ScopesResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ScopesResult'
    public baboonTypeIdentifier() {
        return ScopesResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ScopesResult_JsonCodec())
    public static get instance(): ScopesResult_JsonCodec {
        return ScopesResult_JsonCodec.lazyInstance.value
    }
}

export class ScopesResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ScopesResult, writer: BaboonBinWriter): void {
        if (this !== ScopesResult_UEBACodec.lazyInstance.value) {
            ScopesResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.items).length);
            for (const item of value.items) {
                ScopeSummary_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.items).length);
            for (const item of value.items) {
                ScopeSummary_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ScopesResult {
        if (this !== ScopesResult_UEBACodec .lazyInstance.value) {
            return ScopesResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const items = Array.from({ length: BinTools.readCount(reader) }, () => ScopeSummary_UEBACodec.instance.decode(ctx, reader));
        return new ScopesResult(
            items,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ScopesResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ScopesResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ScopesResult'
    public baboonTypeIdentifier() {
        return ScopesResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ScopesResult_UEBACodec())
    public static get instance(): ScopesResult_UEBACodec {
        return ScopesResult_UEBACodec.lazyInstance.value
    }
}