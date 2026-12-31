import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Requirement implements BaboonGeneratedLatest {
    private readonly _attribute: string;
    private readonly _values: Array<string>;

    constructor(attribute: string, values: Array<string>) {
        this._attribute = attribute
        this._values = values
    }

    public get attribute(): string {
        return this._attribute;
    }
    public get values(): Array<string> {
        return this._values;
    }

    public toJSON(): Record<string, unknown> {
        return {
            attribute: this._attribute,
            values: this._values
        };
    }

    public with(overrides: {attribute?: string; values?: Array<string>}): Requirement {
        return new Requirement(
            'attribute' in overrides ? overrides.attribute! : this._attribute,
            'values' in overrides ? overrides.values! : this._values
        );
    }

    public static fromPlain(obj: {attribute: string; values: Array<string>}): Requirement {
        return new Requirement(
            obj.attribute,
            obj.values
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Requirement.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Requirement.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Requirement'
    public baboonTypeIdentifier() {
        return Requirement.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Requirement.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Requirement.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Requirement.BaboonMinReaderVersions
    }
    public static jsonCodec(): Requirement_JsonCodec {
        return Requirement_JsonCodec.instance
    }
    public static binCodec(): Requirement_UEBACodec {
        return Requirement_UEBACodec.instance
    }
}

export class Requirement_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Requirement): unknown {
        if (this !== Requirement_JsonCodec.lazyInstance.value) {
          return Requirement_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "attribute": value.attribute,
            "values": Array.from(value.values),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Requirement {
        if (this !== Requirement_JsonCodec .lazyInstance.value) {
            return Requirement_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Requirement (
            obj["attribute"] as string,
            (obj["values"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Requirement_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Requirement_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Requirement'
    public baboonTypeIdentifier() {
        return Requirement_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Requirement_JsonCodec())
    public static get instance(): Requirement_JsonCodec {
        return Requirement_JsonCodec.lazyInstance.value
    }
}

export class Requirement_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Requirement, writer: BaboonBinWriter): void {
        if (this !== Requirement_UEBACodec.lazyInstance.value) {
            Requirement_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.attribute);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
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
            BinTools.writeString(writer, value.attribute);
            BinTools.writeI32(writer, Array.from(value.values).length);
            for (const item of value.values) {
                BinTools.writeString(writer, item);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Requirement {
        if (this !== Requirement_UEBACodec .lazyInstance.value) {
            return Requirement_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const attribute = BinTools.readString(reader);
        const values = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new Requirement(
            attribute,
            values,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Requirement_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Requirement_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Requirement'
    public baboonTypeIdentifier() {
        return Requirement_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Requirement_UEBACodec())
    public static get instance(): Requirement_UEBACodec {
        return Requirement_UEBACodec.lazyInstance.value
    }
}