import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class Ref implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _revision: number;

    constructor(id: string, revision: number) {
        this._id = id
        this._revision = revision
    }

    public get id(): string {
        return this._id;
    }
    public get revision(): number {
        return this._revision;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            revision: this._revision
        };
    }

    public with(overrides: {id?: string; revision?: number}): Ref {
        return new Ref(
            'id' in overrides ? overrides.id! : this._id,
            'revision' in overrides ? overrides.revision! : this._revision
        );
    }

    public static fromPlain(obj: {id: string; revision: number}): Ref {
        return new Ref(
            obj.id,
            obj.revision
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Ref.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Ref.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Ref'
    public baboonTypeIdentifier() {
        return Ref.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Ref.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Ref.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Ref.BaboonMinReaderVersions
    }
    public static jsonCodec(): Ref_JsonCodec {
        return Ref_JsonCodec.instance
    }
    public static binCodec(): Ref_UEBACodec {
        return Ref_UEBACodec.instance
    }
}

export class Ref_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Ref): unknown {
        if (this !== Ref_JsonCodec.lazyInstance.value) {
          return Ref_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "revision": value.revision,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Ref {
        if (this !== Ref_JsonCodec .lazyInstance.value) {
            return Ref_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Ref (
            obj["id"] as string,
            BaboonJsonDecode.i32(obj["revision"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Ref_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Ref_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Ref'
    public baboonTypeIdentifier() {
        return Ref_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Ref_JsonCodec())
    public static get instance(): Ref_JsonCodec {
        return Ref_JsonCodec.lazyInstance.value
    }
}

export class Ref_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Ref, writer: BaboonBinWriter): void {
        if (this !== Ref_UEBACodec.lazyInstance.value) {
            Ref_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.id);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.id);
            BinTools.writeI32(writer, value.revision);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Ref {
        if (this !== Ref_UEBACodec .lazyInstance.value) {
            return Ref_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readUuid(reader);
        const revision = BinTools.readI32(reader);
        return new Ref(
            id,
            revision,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Ref_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Ref_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Ref'
    public baboonTypeIdentifier() {
        return Ref_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Ref_UEBACodec())
    public static get instance(): Ref_UEBACodec {
        return Ref_UEBACodec.lazyInstance.value
    }
}