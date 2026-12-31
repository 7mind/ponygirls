import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ValuesResult implements BaboonGeneratedLatest {
    private readonly _values: Array<string>;

    constructor(values: Array<string>) {
        this._values = values
    }

    public get values(): Array<string> {
        return this._values;
    }

    public toJSON(): Record<string, unknown> {
        return {
            values: this._values
        };
    }

    public with(overrides: {values?: Array<string>}): ValuesResult {
        return new ValuesResult(
            'values' in overrides ? overrides.values! : this._values
        );
    }

    public static fromPlain(obj: {values: Array<string>}): ValuesResult {
        return new ValuesResult(
            obj.values
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ValuesResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return ValuesResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#ValuesResult'
    public baboonTypeIdentifier() {
        return ValuesResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ValuesResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ValuesResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ValuesResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ValuesResult_JsonCodec {
        return ValuesResult_JsonCodec.instance
    }
    public static binCodec(): ValuesResult_UEBACodec {
        return ValuesResult_UEBACodec.instance
    }
}

export class ValuesResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ValuesResult): unknown {
        if (this !== ValuesResult_JsonCodec.lazyInstance.value) {
          return ValuesResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "values": Array.from(value.values),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ValuesResult {
        if (this !== ValuesResult_JsonCodec .lazyInstance.value) {
            return ValuesResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ValuesResult (
            (obj["values"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ValuesResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return ValuesResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#ValuesResult'
    public baboonTypeIdentifier() {
        return ValuesResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ValuesResult_JsonCodec())
    public static get instance(): ValuesResult_JsonCodec {
        return ValuesResult_JsonCodec.lazyInstance.value
    }
}

export class ValuesResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ValuesResult, writer: BaboonBinWriter): void {
        if (this !== ValuesResult_UEBACodec.lazyInstance.value) {
            ValuesResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.values).length);
            for (const item of value.values) {
                BinTools.writeString(buffer, item);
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
            BinTools.writeI32(writer, Array.from(value.values).length);
            for (const item of value.values) {
                BinTools.writeString(writer, item);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ValuesResult {
        if (this !== ValuesResult_UEBACodec .lazyInstance.value) {
            return ValuesResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const values = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new ValuesResult(
            values,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ValuesResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return ValuesResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#ValuesResult'
    public baboonTypeIdentifier() {
        return ValuesResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ValuesResult_UEBACodec())
    public static get instance(): ValuesResult_UEBACodec {
        return ValuesResult_UEBACodec.lazyInstance.value
    }
}