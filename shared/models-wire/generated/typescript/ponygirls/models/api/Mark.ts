import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Mark implements BaboonGeneratedLatest {
    private readonly _at: string;
    private readonly _id: string;

    constructor(at: string, id: string) {
        this._at = at
        this._id = id
    }

    public get at(): string {
        return this._at;
    }
    public get id(): string {
        return this._id;
    }

    public toJSON(): Record<string, unknown> {
        return {
            at: this._at,
            id: this._id
        };
    }

    public with(overrides: {at?: string; id?: string}): Mark {
        return new Mark(
            'at' in overrides ? overrides.at! : this._at,
            'id' in overrides ? overrides.id! : this._id
        );
    }

    public static fromPlain(obj: {at: string; id: string}): Mark {
        return new Mark(
            obj.at,
            obj.id
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Mark.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Mark.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Mark'
    public baboonTypeIdentifier() {
        return Mark.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Mark.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Mark.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Mark.BaboonMinReaderVersions
    }
    public static jsonCodec(): Mark_JsonCodec {
        return Mark_JsonCodec.instance
    }
    public static binCodec(): Mark_UEBACodec {
        return Mark_UEBACodec.instance
    }
}

export class Mark_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Mark): unknown {
        if (this !== Mark_JsonCodec.lazyInstance.value) {
          return Mark_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "at": value.at,
            "id": value.id,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Mark {
        if (this !== Mark_JsonCodec .lazyInstance.value) {
            return Mark_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Mark (
            obj["at"] as string,
            obj["id"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Mark_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Mark_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Mark'
    public baboonTypeIdentifier() {
        return Mark_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Mark_JsonCodec())
    public static get instance(): Mark_JsonCodec {
        return Mark_JsonCodec.lazyInstance.value
    }
}

export class Mark_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Mark, writer: BaboonBinWriter): void {
        if (this !== Mark_UEBACodec.lazyInstance.value) {
            Mark_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.at);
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
                BinTools.writeString(buffer, value.id);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.at);
            BinTools.writeString(writer, value.id);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Mark {
        if (this !== Mark_UEBACodec .lazyInstance.value) {
            return Mark_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const at = BinTools.readString(reader);
        const id = BinTools.readString(reader);
        return new Mark(
            at,
            id,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Mark_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Mark_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Mark'
    public baboonTypeIdentifier() {
        return Mark_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Mark_UEBACodec())
    public static get instance(): Mark_UEBACodec {
        return Mark_UEBACodec.lazyInstance.value
    }
}