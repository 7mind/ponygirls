import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class Facet implements BaboonGeneratedLatest {
    private readonly _value: string;
    private readonly _count: number;

    constructor(value: string, count: number) {
        this._value = value
        this._count = count
    }

    public get value(): string {
        return this._value;
    }
    public get count(): number {
        return this._count;
    }

    public toJSON(): Record<string, unknown> {
        return {
            value: this._value,
            count: this._count
        };
    }

    public with(overrides: {value?: string; count?: number}): Facet {
        return new Facet(
            'value' in overrides ? overrides.value! : this._value,
            'count' in overrides ? overrides.count! : this._count
        );
    }

    public static fromPlain(obj: {value: string; count: number}): Facet {
        return new Facet(
            obj.value,
            obj.count
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Facet.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Facet.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Facet'
    public baboonTypeIdentifier() {
        return Facet.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Facet.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Facet.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Facet.BaboonMinReaderVersions
    }
    public static jsonCodec(): Facet_JsonCodec {
        return Facet_JsonCodec.instance
    }
    public static binCodec(): Facet_UEBACodec {
        return Facet_UEBACodec.instance
    }
}

export class Facet_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Facet): unknown {
        if (this !== Facet_JsonCodec.lazyInstance.value) {
          return Facet_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "value": value.value,
            "count": value.count,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Facet {
        if (this !== Facet_JsonCodec .lazyInstance.value) {
            return Facet_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Facet (
            obj["value"] as string,
            BaboonJsonDecode.i32(obj["count"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Facet_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Facet_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Facet'
    public baboonTypeIdentifier() {
        return Facet_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Facet_JsonCodec())
    public static get instance(): Facet_JsonCodec {
        return Facet_JsonCodec.lazyInstance.value
    }
}

export class Facet_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Facet, writer: BaboonBinWriter): void {
        if (this !== Facet_UEBACodec.lazyInstance.value) {
            Facet_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.value);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.count);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.value);
            BinTools.writeI32(writer, value.count);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Facet {
        if (this !== Facet_UEBACodec .lazyInstance.value) {
            return Facet_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const value = BinTools.readString(reader);
        const count = BinTools.readI32(reader);
        return new Facet(
            value,
            count,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Facet_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Facet_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Facet'
    public baboonTypeIdentifier() {
        return Facet_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Facet_UEBACodec())
    public static get instance(): Facet_UEBACodec {
        return Facet_UEBACodec.lazyInstance.value
    }
}