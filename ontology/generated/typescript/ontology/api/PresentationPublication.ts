import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'

export class PresentationPublication implements BaboonGeneratedLatest {
    private readonly _presentationId: string;
    private readonly _reservedSourceRef: Ref;
    private readonly _payloadDigest: string;

    constructor(presentationId: string, reservedSourceRef: Ref, payloadDigest: string) {
        this._presentationId = presentationId
        this._reservedSourceRef = reservedSourceRef
        this._payloadDigest = payloadDigest
    }

    public get presentationId(): string {
        return this._presentationId;
    }
    public get reservedSourceRef(): Ref {
        return this._reservedSourceRef;
    }
    public get payloadDigest(): string {
        return this._payloadDigest;
    }

    public toJSON(): Record<string, unknown> {
        return {
            presentationId: this._presentationId,
            reservedSourceRef: this._reservedSourceRef,
            payloadDigest: this._payloadDigest
        };
    }

    public with(overrides: {presentationId?: string; reservedSourceRef?: Ref; payloadDigest?: string}): PresentationPublication {
        return new PresentationPublication(
            'presentationId' in overrides ? overrides.presentationId! : this._presentationId,
            'reservedSourceRef' in overrides ? overrides.reservedSourceRef! : this._reservedSourceRef,
            'payloadDigest' in overrides ? overrides.payloadDigest! : this._payloadDigest
        );
    }

    public static fromPlain(obj: {presentationId: string; reservedSourceRef: Ref; payloadDigest: string}): PresentationPublication {
        return new PresentationPublication(
            obj.presentationId,
            obj.reservedSourceRef,
            obj.payloadDigest
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentationPublication.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentationPublication.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#PresentationPublication'
    public baboonTypeIdentifier() {
        return PresentationPublication.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return PresentationPublication.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return PresentationPublication.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return PresentationPublication.BaboonMinReaderVersions
    }
    public static jsonCodec(): PresentationPublication_JsonCodec {
        return PresentationPublication_JsonCodec.instance
    }
    public static binCodec(): PresentationPublication_UEBACodec {
        return PresentationPublication_UEBACodec.instance
    }
}

export class PresentationPublication_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PresentationPublication): unknown {
        if (this !== PresentationPublication_JsonCodec.lazyInstance.value) {
          return PresentationPublication_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "presentationId": value.presentationId,
            "reservedSourceRef": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.reservedSourceRef),
            "payloadDigest": value.payloadDigest,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PresentationPublication {
        if (this !== PresentationPublication_JsonCodec .lazyInstance.value) {
            return PresentationPublication_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PresentationPublication (
            obj["presentationId"] as string,
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["reservedSourceRef"]),
            obj["payloadDigest"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentationPublication_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentationPublication_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#PresentationPublication'
    public baboonTypeIdentifier() {
        return PresentationPublication_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PresentationPublication_JsonCodec())
    public static get instance(): PresentationPublication_JsonCodec {
        return PresentationPublication_JsonCodec.lazyInstance.value
    }
}

export class PresentationPublication_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PresentationPublication, writer: BaboonBinWriter): void {
        if (this !== PresentationPublication_UEBACodec.lazyInstance.value) {
            PresentationPublication_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.presentationId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                Ref_UEBACodec.instance.encode(ctx, value.reservedSourceRef, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 21)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.payloadDigest);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.presentationId);
            Ref_UEBACodec.instance.encode(ctx, value.reservedSourceRef, writer);
            BinTools.writeString(writer, value.payloadDigest);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PresentationPublication {
        if (this !== PresentationPublication_UEBACodec .lazyInstance.value) {
            return PresentationPublication_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const presentationId = BinTools.readUuid(reader);
        const reservedSourceRef = Ref_UEBACodec.instance.decode(ctx, reader);
        const payloadDigest = BinTools.readString(reader);
        return new PresentationPublication(
            presentationId,
            reservedSourceRef,
            payloadDigest,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentationPublication_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentationPublication_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#PresentationPublication'
    public baboonTypeIdentifier() {
        return PresentationPublication_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PresentationPublication_UEBACodec())
    public static get instance(): PresentationPublication_UEBACodec {
        return PresentationPublication_UEBACodec.lazyInstance.value
    }
}