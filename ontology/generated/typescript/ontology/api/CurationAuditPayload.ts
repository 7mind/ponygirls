import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class CurationAuditPayload implements BaboonGeneratedLatest {
    private readonly _encoding: string;
    private readonly _content: string;
    private readonly _digest: string;
    private readonly _bytes: bigint;

    constructor(encoding: string, content: string, digest: string, bytes: bigint) {
        this._encoding = encoding
        this._content = content
        this._digest = digest
        this._bytes = bytes
    }

    public get encoding(): string {
        return this._encoding;
    }
    public get content(): string {
        return this._content;
    }
    public get digest(): string {
        return this._digest;
    }
    public get bytes(): bigint {
        return this._bytes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            encoding: this._encoding,
            content: this._content,
            digest: this._digest,
            bytes: this._bytes
        };
    }

    public with(overrides: {encoding?: string; content?: string; digest?: string; bytes?: bigint}): CurationAuditPayload {
        return new CurationAuditPayload(
            'encoding' in overrides ? overrides.encoding! : this._encoding,
            'content' in overrides ? overrides.content! : this._content,
            'digest' in overrides ? overrides.digest! : this._digest,
            'bytes' in overrides ? overrides.bytes! : this._bytes
        );
    }

    public static fromPlain(obj: {encoding: string; content: string; digest: string; bytes: bigint}): CurationAuditPayload {
        return new CurationAuditPayload(
            obj.encoding,
            obj.content,
            obj.digest,
            obj.bytes
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAuditPayload.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAuditPayload.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAuditPayload'
    public baboonTypeIdentifier() {
        return CurationAuditPayload.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CurationAuditPayload.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CurationAuditPayload.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CurationAuditPayload.BaboonMinReaderVersions
    }
    public static jsonCodec(): CurationAuditPayload_JsonCodec {
        return CurationAuditPayload_JsonCodec.instance
    }
    public static binCodec(): CurationAuditPayload_UEBACodec {
        return CurationAuditPayload_UEBACodec.instance
    }
}

export class CurationAuditPayload_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationAuditPayload): unknown {
        if (this !== CurationAuditPayload_JsonCodec.lazyInstance.value) {
          return CurationAuditPayload_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "encoding": value.encoding,
            "content": value.content,
            "digest": value.digest,
            "bytes": value.bytes.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationAuditPayload {
        if (this !== CurationAuditPayload_JsonCodec .lazyInstance.value) {
            return CurationAuditPayload_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CurationAuditPayload (
            obj["encoding"] as string,
            obj["content"] as string,
            obj["digest"] as string,
            BaboonJsonDecode.i64(obj["bytes"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAuditPayload_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAuditPayload_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAuditPayload'
    public baboonTypeIdentifier() {
        return CurationAuditPayload_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAuditPayload_JsonCodec())
    public static get instance(): CurationAuditPayload_JsonCodec {
        return CurationAuditPayload_JsonCodec.lazyInstance.value
    }
}

export class CurationAuditPayload_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationAuditPayload, writer: BaboonBinWriter): void {
        if (this !== CurationAuditPayload_UEBACodec.lazyInstance.value) {
            CurationAuditPayload_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.content);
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
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.bytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.encoding);
            BinTools.writeString(writer, value.content);
            BinTools.writeString(writer, value.digest);
            BinTools.writeI64(writer, value.bytes);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationAuditPayload {
        if (this !== CurationAuditPayload_UEBACodec .lazyInstance.value) {
            return CurationAuditPayload_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const encoding = BinTools.readString(reader);
        const content = BinTools.readString(reader);
        const digest = BinTools.readString(reader);
        const bytes = BinTools.readI64(reader);
        return new CurationAuditPayload(
            encoding,
            content,
            digest,
            bytes,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAuditPayload_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAuditPayload_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAuditPayload'
    public baboonTypeIdentifier() {
        return CurationAuditPayload_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAuditPayload_UEBACodec())
    public static get instance(): CurationAuditPayload_UEBACodec {
        return CurationAuditPayload_UEBACodec.lazyInstance.value
    }
}