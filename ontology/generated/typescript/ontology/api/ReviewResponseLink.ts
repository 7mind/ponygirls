import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'

export class ReviewResponseLink implements BaboonGeneratedLatest {
    private readonly _presentationId: string;
    private readonly _judgmentId: string;
    private readonly _presentationSource: Ref;
    private readonly _payloadDigest: string;

    constructor(presentationId: string, judgmentId: string, presentationSource: Ref, payloadDigest: string) {
        this._presentationId = presentationId
        this._judgmentId = judgmentId
        this._presentationSource = presentationSource
        this._payloadDigest = payloadDigest
    }

    public get presentationId(): string {
        return this._presentationId;
    }
    public get judgmentId(): string {
        return this._judgmentId;
    }
    public get presentationSource(): Ref {
        return this._presentationSource;
    }
    public get payloadDigest(): string {
        return this._payloadDigest;
    }

    public toJSON(): Record<string, unknown> {
        return {
            presentationId: this._presentationId,
            judgmentId: this._judgmentId,
            presentationSource: this._presentationSource,
            payloadDigest: this._payloadDigest
        };
    }

    public with(overrides: {presentationId?: string; judgmentId?: string; presentationSource?: Ref; payloadDigest?: string}): ReviewResponseLink {
        return new ReviewResponseLink(
            'presentationId' in overrides ? overrides.presentationId! : this._presentationId,
            'judgmentId' in overrides ? overrides.judgmentId! : this._judgmentId,
            'presentationSource' in overrides ? overrides.presentationSource! : this._presentationSource,
            'payloadDigest' in overrides ? overrides.payloadDigest! : this._payloadDigest
        );
    }

    public static fromPlain(obj: {presentationId: string; judgmentId: string; presentationSource: Ref; payloadDigest: string}): ReviewResponseLink {
        return new ReviewResponseLink(
            obj.presentationId,
            obj.judgmentId,
            obj.presentationSource,
            obj.payloadDigest
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReviewResponseLink.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReviewResponseLink.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReviewResponseLink'
    public baboonTypeIdentifier() {
        return ReviewResponseLink.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ReviewResponseLink.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ReviewResponseLink.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ReviewResponseLink.BaboonMinReaderVersions
    }
    public static jsonCodec(): ReviewResponseLink_JsonCodec {
        return ReviewResponseLink_JsonCodec.instance
    }
    public static binCodec(): ReviewResponseLink_UEBACodec {
        return ReviewResponseLink_UEBACodec.instance
    }
}

export class ReviewResponseLink_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ReviewResponseLink): unknown {
        if (this !== ReviewResponseLink_JsonCodec.lazyInstance.value) {
          return ReviewResponseLink_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "presentationId": value.presentationId,
            "judgmentId": value.judgmentId,
            "presentationSource": Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, value.presentationSource),
            "payloadDigest": value.payloadDigest,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ReviewResponseLink {
        if (this !== ReviewResponseLink_JsonCodec .lazyInstance.value) {
            return ReviewResponseLink_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ReviewResponseLink (
            obj["presentationId"] as string,
            obj["judgmentId"] as string,
            Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["presentationSource"]),
            obj["payloadDigest"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReviewResponseLink_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReviewResponseLink_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReviewResponseLink'
    public baboonTypeIdentifier() {
        return ReviewResponseLink_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReviewResponseLink_JsonCodec())
    public static get instance(): ReviewResponseLink_JsonCodec {
        return ReviewResponseLink_JsonCodec.lazyInstance.value
    }
}

export class ReviewResponseLink_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ReviewResponseLink, writer: BaboonBinWriter): void {
        if (this !== ReviewResponseLink_UEBACodec.lazyInstance.value) {
            ReviewResponseLink_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeUuid(buffer, value.judgmentId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                Ref_UEBACodec.instance.encode(ctx, value.presentationSource, buffer);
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
            BinTools.writeUuid(writer, value.judgmentId);
            Ref_UEBACodec.instance.encode(ctx, value.presentationSource, writer);
            BinTools.writeString(writer, value.payloadDigest);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ReviewResponseLink {
        if (this !== ReviewResponseLink_UEBACodec .lazyInstance.value) {
            return ReviewResponseLink_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const presentationId = BinTools.readUuid(reader);
        const judgmentId = BinTools.readUuid(reader);
        const presentationSource = Ref_UEBACodec.instance.decode(ctx, reader);
        const payloadDigest = BinTools.readString(reader);
        return new ReviewResponseLink(
            presentationId,
            judgmentId,
            presentationSource,
            payloadDigest,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReviewResponseLink_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReviewResponseLink_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReviewResponseLink'
    public baboonTypeIdentifier() {
        return ReviewResponseLink_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReviewResponseLink_UEBACodec())
    public static get instance(): ReviewResponseLink_UEBACodec {
        return ReviewResponseLink_UEBACodec.lazyInstance.value
    }
}