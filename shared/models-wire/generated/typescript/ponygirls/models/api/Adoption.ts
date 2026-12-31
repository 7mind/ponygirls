import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Adoption implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _source: string;
    private readonly _at: string;

    constructor(id: string, source: string, at: string) {
        this._id = id
        this._source = source
        this._at = at
    }

    public get id(): string {
        return this._id;
    }
    public get source(): string {
        return this._source;
    }
    public get at(): string {
        return this._at;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            source: this._source,
            at: this._at
        };
    }

    public with(overrides: {id?: string; source?: string; at?: string}): Adoption {
        return new Adoption(
            'id' in overrides ? overrides.id! : this._id,
            'source' in overrides ? overrides.source! : this._source,
            'at' in overrides ? overrides.at! : this._at
        );
    }

    public static fromPlain(obj: {id: string; source: string; at: string}): Adoption {
        return new Adoption(
            obj.id,
            obj.source,
            obj.at
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Adoption.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Adoption.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Adoption'
    public baboonTypeIdentifier() {
        return Adoption.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Adoption.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Adoption.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Adoption.BaboonMinReaderVersions
    }
    public static jsonCodec(): Adoption_JsonCodec {
        return Adoption_JsonCodec.instance
    }
    public static binCodec(): Adoption_UEBACodec {
        return Adoption_UEBACodec.instance
    }
}

export class Adoption_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Adoption): unknown {
        if (this !== Adoption_JsonCodec.lazyInstance.value) {
          return Adoption_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "source": value.source,
            "at": value.at,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Adoption {
        if (this !== Adoption_JsonCodec .lazyInstance.value) {
            return Adoption_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Adoption (
            obj["id"] as string,
            obj["source"] as string,
            obj["at"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Adoption_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Adoption_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Adoption'
    public baboonTypeIdentifier() {
        return Adoption_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Adoption_JsonCodec())
    public static get instance(): Adoption_JsonCodec {
        return Adoption_JsonCodec.lazyInstance.value
    }
}

export class Adoption_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Adoption, writer: BaboonBinWriter): void {
        if (this !== Adoption_UEBACodec.lazyInstance.value) {
            Adoption_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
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
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.source);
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
                BinTools.writeString(buffer, value.at);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.id);
            BinTools.writeString(writer, value.source);
            BinTools.writeString(writer, value.at);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Adoption {
        if (this !== Adoption_UEBACodec .lazyInstance.value) {
            return Adoption_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const source = BinTools.readString(reader);
        const at = BinTools.readString(reader);
        return new Adoption(
            id,
            source,
            at,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Adoption_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Adoption_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Adoption'
    public baboonTypeIdentifier() {
        return Adoption_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Adoption_UEBACodec())
    public static get instance(): Adoption_UEBACodec {
        return Adoption_UEBACodec.lazyInstance.value
    }
}