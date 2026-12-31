import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Judgment, Judgment_JsonCodec, Judgment_UEBACodec} from './Judgment.js'

export class JudgmentsResult implements BaboonGeneratedLatest {
    private readonly _items: Array<Judgment>;

    constructor(items: Array<Judgment>) {
        this._items = items
    }

    public get items(): Array<Judgment> {
        return this._items;
    }

    public toJSON(): Record<string, unknown> {
        return {
            items: this._items
        };
    }

    public with(overrides: {items?: Array<Judgment>}): JudgmentsResult {
        return new JudgmentsResult(
            'items' in overrides ? overrides.items! : this._items
        );
    }

    public static fromPlain(obj: {items: Array<Judgment>}): JudgmentsResult {
        return new JudgmentsResult(
            obj.items
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return JudgmentsResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return JudgmentsResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#JudgmentsResult'
    public baboonTypeIdentifier() {
        return JudgmentsResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return JudgmentsResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return JudgmentsResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return JudgmentsResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): JudgmentsResult_JsonCodec {
        return JudgmentsResult_JsonCodec.instance
    }
    public static binCodec(): JudgmentsResult_UEBACodec {
        return JudgmentsResult_UEBACodec.instance
    }
}

export class JudgmentsResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: JudgmentsResult): unknown {
        if (this !== JudgmentsResult_JsonCodec.lazyInstance.value) {
          return JudgmentsResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "items": Array.from(value.items).map(item => Judgment_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): JudgmentsResult {
        if (this !== JudgmentsResult_JsonCodec .lazyInstance.value) {
            return JudgmentsResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new JudgmentsResult (
            (obj["items"] as unknown[]).map(item => Judgment_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return JudgmentsResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return JudgmentsResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#JudgmentsResult'
    public baboonTypeIdentifier() {
        return JudgmentsResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JudgmentsResult_JsonCodec())
    public static get instance(): JudgmentsResult_JsonCodec {
        return JudgmentsResult_JsonCodec.lazyInstance.value
    }
}

export class JudgmentsResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: JudgmentsResult, writer: BaboonBinWriter): void {
        if (this !== JudgmentsResult_UEBACodec.lazyInstance.value) {
            JudgmentsResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                Judgment_UEBACodec.instance.encode(ctx, item, buffer);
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
                Judgment_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): JudgmentsResult {
        if (this !== JudgmentsResult_UEBACodec .lazyInstance.value) {
            return JudgmentsResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const items = Array.from({ length: BinTools.readCount(reader) }, () => Judgment_UEBACodec.instance.decode(ctx, reader));
        return new JudgmentsResult(
            items,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return JudgmentsResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return JudgmentsResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#JudgmentsResult'
    public baboonTypeIdentifier() {
        return JudgmentsResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JudgmentsResult_UEBACodec())
    public static get instance(): JudgmentsResult_UEBACodec {
        return JudgmentsResult_UEBACodec.lazyInstance.value
    }
}