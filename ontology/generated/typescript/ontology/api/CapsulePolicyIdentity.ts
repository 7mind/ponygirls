import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class CapsulePolicyIdentity implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _digest: string;

    constructor(id: string, digest: string) {
        this._id = id
        this._digest = digest
    }

    public get id(): string {
        return this._id;
    }
    public get digest(): string {
        return this._digest;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            digest: this._digest
        };
    }

    public with(overrides: {id?: string; digest?: string}): CapsulePolicyIdentity {
        return new CapsulePolicyIdentity(
            'id' in overrides ? overrides.id! : this._id,
            'digest' in overrides ? overrides.digest! : this._digest
        );
    }

    public static fromPlain(obj: {id: string; digest: string}): CapsulePolicyIdentity {
        return new CapsulePolicyIdentity(
            obj.id,
            obj.digest
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsulePolicyIdentity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsulePolicyIdentity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsulePolicyIdentity'
    public baboonTypeIdentifier() {
        return CapsulePolicyIdentity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CapsulePolicyIdentity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CapsulePolicyIdentity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CapsulePolicyIdentity.BaboonMinReaderVersions
    }
    public static jsonCodec(): CapsulePolicyIdentity_JsonCodec {
        return CapsulePolicyIdentity_JsonCodec.instance
    }
    public static binCodec(): CapsulePolicyIdentity_UEBACodec {
        return CapsulePolicyIdentity_UEBACodec.instance
    }
}

export class CapsulePolicyIdentity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CapsulePolicyIdentity): unknown {
        if (this !== CapsulePolicyIdentity_JsonCodec.lazyInstance.value) {
          return CapsulePolicyIdentity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "digest": value.digest,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CapsulePolicyIdentity {
        if (this !== CapsulePolicyIdentity_JsonCodec .lazyInstance.value) {
            return CapsulePolicyIdentity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CapsulePolicyIdentity (
            obj["id"] as string,
            obj["digest"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsulePolicyIdentity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsulePolicyIdentity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsulePolicyIdentity'
    public baboonTypeIdentifier() {
        return CapsulePolicyIdentity_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsulePolicyIdentity_JsonCodec())
    public static get instance(): CapsulePolicyIdentity_JsonCodec {
        return CapsulePolicyIdentity_JsonCodec.lazyInstance.value
    }
}

export class CapsulePolicyIdentity_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CapsulePolicyIdentity, writer: BaboonBinWriter): void {
        if (this !== CapsulePolicyIdentity_UEBACodec.lazyInstance.value) {
            CapsulePolicyIdentity_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.digest);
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
            BinTools.writeString(writer, value.digest);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CapsulePolicyIdentity {
        if (this !== CapsulePolicyIdentity_UEBACodec .lazyInstance.value) {
            return CapsulePolicyIdentity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const digest = BinTools.readString(reader);
        return new CapsulePolicyIdentity(
            id,
            digest,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsulePolicyIdentity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsulePolicyIdentity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsulePolicyIdentity'
    public baboonTypeIdentifier() {
        return CapsulePolicyIdentity_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsulePolicyIdentity_UEBACodec())
    public static get instance(): CapsulePolicyIdentity_UEBACodec {
        return CapsulePolicyIdentity_UEBACodec.lazyInstance.value
    }
}