import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ReportedBoundaryDigest implements BaboonGeneratedLatest {
    private readonly _encoding: string;
    private readonly _digest: string;

    constructor(encoding: string, digest: string) {
        this._encoding = encoding
        this._digest = digest
    }

    public get encoding(): string {
        return this._encoding;
    }
    public get digest(): string {
        return this._digest;
    }

    public toJSON(): Record<string, unknown> {
        return {
            encoding: this._encoding,
            digest: this._digest
        };
    }

    public with(overrides: {encoding?: string; digest?: string}): ReportedBoundaryDigest {
        return new ReportedBoundaryDigest(
            'encoding' in overrides ? overrides.encoding! : this._encoding,
            'digest' in overrides ? overrides.digest! : this._digest
        );
    }

    public static fromPlain(obj: {encoding: string; digest: string}): ReportedBoundaryDigest {
        return new ReportedBoundaryDigest(
            obj.encoding,
            obj.digest
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReportedBoundaryDigest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReportedBoundaryDigest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReportedBoundaryDigest'
    public baboonTypeIdentifier() {
        return ReportedBoundaryDigest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ReportedBoundaryDigest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ReportedBoundaryDigest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ReportedBoundaryDigest.BaboonMinReaderVersions
    }
    public static jsonCodec(): ReportedBoundaryDigest_JsonCodec {
        return ReportedBoundaryDigest_JsonCodec.instance
    }
    public static binCodec(): ReportedBoundaryDigest_UEBACodec {
        return ReportedBoundaryDigest_UEBACodec.instance
    }
}

export class ReportedBoundaryDigest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ReportedBoundaryDigest): unknown {
        if (this !== ReportedBoundaryDigest_JsonCodec.lazyInstance.value) {
          return ReportedBoundaryDigest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "encoding": value.encoding,
            "digest": value.digest,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ReportedBoundaryDigest {
        if (this !== ReportedBoundaryDigest_JsonCodec .lazyInstance.value) {
            return ReportedBoundaryDigest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ReportedBoundaryDigest (
            obj["encoding"] as string,
            obj["digest"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReportedBoundaryDigest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReportedBoundaryDigest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReportedBoundaryDigest'
    public baboonTypeIdentifier() {
        return ReportedBoundaryDigest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReportedBoundaryDigest_JsonCodec())
    public static get instance(): ReportedBoundaryDigest_JsonCodec {
        return ReportedBoundaryDigest_JsonCodec.lazyInstance.value
    }
}

export class ReportedBoundaryDigest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ReportedBoundaryDigest, writer: BaboonBinWriter): void {
        if (this !== ReportedBoundaryDigest_UEBACodec.lazyInstance.value) {
            ReportedBoundaryDigest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.encoding);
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
            BinTools.writeString(writer, value.encoding);
            BinTools.writeString(writer, value.digest);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ReportedBoundaryDigest {
        if (this !== ReportedBoundaryDigest_UEBACodec .lazyInstance.value) {
            return ReportedBoundaryDigest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const encoding = BinTools.readString(reader);
        const digest = BinTools.readString(reader);
        return new ReportedBoundaryDigest(
            encoding,
            digest,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReportedBoundaryDigest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReportedBoundaryDigest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReportedBoundaryDigest'
    public baboonTypeIdentifier() {
        return ReportedBoundaryDigest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReportedBoundaryDigest_UEBACodec())
    public static get instance(): ReportedBoundaryDigest_UEBACodec {
        return ReportedBoundaryDigest_UEBACodec.lazyInstance.value
    }
}