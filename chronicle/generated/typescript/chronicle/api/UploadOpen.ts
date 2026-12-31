import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Completion, Completion_JsonCodec, Completion_UEBACodec} from './Completion.js'
import {Metadata, Metadata_JsonCodec, Metadata_UEBACodec} from './Metadata.js'
import {SourceIdentity, SourceIdentity_JsonCodec, SourceIdentity_UEBACodec} from './SourceIdentity.js'
import {UploadBase, UploadBase_JsonCodec, UploadBase_UEBACodec} from './UploadBase.js'

export class UploadOpen implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _source: SourceIdentity;
    private readonly _expectedRevision: number;
    private readonly _rawPath: string;
    private readonly _base: UploadBase | undefined;
    private readonly _digest: string;
    private readonly _rawBytes: bigint;
    private readonly _messageCount: number;
    private readonly _messageChain: string;
    private readonly _completion: Completion;
    private readonly _redacted: boolean;
    private readonly _metadata: Metadata;

    constructor(requestId: string, source: SourceIdentity, expectedRevision: number, rawPath: string, base: UploadBase | undefined, digest: string, rawBytes: bigint, messageCount: number, messageChain: string, completion: Completion, redacted: boolean, metadata: Metadata) {
        this._requestId = requestId
        this._source = source
        this._expectedRevision = expectedRevision
        this._rawPath = rawPath
        this._base = base
        this._digest = digest
        this._rawBytes = rawBytes
        this._messageCount = messageCount
        this._messageChain = messageChain
        this._completion = completion
        this._redacted = redacted
        this._metadata = metadata
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get source(): SourceIdentity {
        return this._source;
    }
    public get expectedRevision(): number {
        return this._expectedRevision;
    }
    public get rawPath(): string {
        return this._rawPath;
    }
    public get base(): UploadBase | undefined {
        return this._base;
    }
    public get digest(): string {
        return this._digest;
    }
    public get rawBytes(): bigint {
        return this._rawBytes;
    }
    public get messageCount(): number {
        return this._messageCount;
    }
    public get messageChain(): string {
        return this._messageChain;
    }
    public get completion(): Completion {
        return this._completion;
    }
    public get redacted(): boolean {
        return this._redacted;
    }
    public get metadata(): Metadata {
        return this._metadata;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            source: this._source,
            expectedRevision: this._expectedRevision,
            rawPath: this._rawPath,
            base: this._base !== undefined ? this._base : undefined,
            digest: this._digest,
            rawBytes: this._rawBytes,
            messageCount: this._messageCount,
            messageChain: this._messageChain,
            completion: this._completion,
            redacted: this._redacted,
            metadata: this._metadata
        };
    }

    public with(overrides: {requestId?: string; source?: SourceIdentity; expectedRevision?: number; rawPath?: string; base?: UploadBase | undefined; digest?: string; rawBytes?: bigint; messageCount?: number; messageChain?: string; completion?: Completion; redacted?: boolean; metadata?: Metadata}): UploadOpen {
        return new UploadOpen(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'source' in overrides ? overrides.source! : this._source,
            'expectedRevision' in overrides ? overrides.expectedRevision! : this._expectedRevision,
            'rawPath' in overrides ? overrides.rawPath! : this._rawPath,
            'base' in overrides ? overrides.base! : this._base,
            'digest' in overrides ? overrides.digest! : this._digest,
            'rawBytes' in overrides ? overrides.rawBytes! : this._rawBytes,
            'messageCount' in overrides ? overrides.messageCount! : this._messageCount,
            'messageChain' in overrides ? overrides.messageChain! : this._messageChain,
            'completion' in overrides ? overrides.completion! : this._completion,
            'redacted' in overrides ? overrides.redacted! : this._redacted,
            'metadata' in overrides ? overrides.metadata! : this._metadata
        );
    }

    public static fromPlain(obj: {requestId: string; source: SourceIdentity; expectedRevision: number; rawPath: string; base: UploadBase | undefined; digest: string; rawBytes: bigint; messageCount: number; messageChain: string; completion: Completion; redacted: boolean; metadata: Metadata}): UploadOpen {
        return new UploadOpen(
            obj.requestId,
            obj.source,
            obj.expectedRevision,
            obj.rawPath,
            obj.base,
            obj.digest,
            obj.rawBytes,
            obj.messageCount,
            obj.messageChain,
            obj.completion,
            obj.redacted,
            obj.metadata
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadOpen.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadOpen.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadOpen'
    public baboonTypeIdentifier() {
        return UploadOpen.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return UploadOpen.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return UploadOpen.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return UploadOpen.BaboonMinReaderVersions
    }
    public static jsonCodec(): UploadOpen_JsonCodec {
        return UploadOpen_JsonCodec.instance
    }
    public static binCodec(): UploadOpen_UEBACodec {
        return UploadOpen_UEBACodec.instance
    }
}

export class UploadOpen_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: UploadOpen): unknown {
        if (this !== UploadOpen_JsonCodec.lazyInstance.value) {
          return UploadOpen_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "source": SourceIdentity_JsonCodec.instance.encode(BaboonCodecContext.Default, value.source),
            "expectedRevision": value.expectedRevision,
            "rawPath": value.rawPath,
            "base": value.base === undefined ? null : UploadBase_JsonCodec.instance.encode(BaboonCodecContext.Default, value.base),
            "digest": value.digest,
            "rawBytes": value.rawBytes.toString(),
            "messageCount": value.messageCount,
            "messageChain": value.messageChain,
            "completion": Completion_JsonCodec.instance.encode(BaboonCodecContext.Default, value.completion),
            "redacted": value.redacted,
            "metadata": Metadata_JsonCodec.instance.encode(BaboonCodecContext.Default, value.metadata),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): UploadOpen {
        if (this !== UploadOpen_JsonCodec .lazyInstance.value) {
            return UploadOpen_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new UploadOpen (
            obj["requestId"] as string,
            SourceIdentity_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["source"]),
            BaboonJsonDecode.i32(obj["expectedRevision"]),
            obj["rawPath"] as string,
            obj["base"] === undefined || obj["base"] === null ? undefined : obj["base"] === undefined || obj["base"] === null ? undefined : UploadBase_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["base"]),
            obj["digest"] as string,
            BaboonJsonDecode.i64(obj["rawBytes"]),
            BaboonJsonDecode.i32(obj["messageCount"]),
            obj["messageChain"] as string,
            Completion_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["completion"]),
            obj["redacted"] as boolean,
            Metadata_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["metadata"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadOpen_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadOpen_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadOpen'
    public baboonTypeIdentifier() {
        return UploadOpen_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UploadOpen_JsonCodec())
    public static get instance(): UploadOpen_JsonCodec {
        return UploadOpen_JsonCodec.lazyInstance.value
    }
}

export class UploadOpen_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: UploadOpen, writer: BaboonBinWriter): void {
        if (this !== UploadOpen_UEBACodec.lazyInstance.value) {
            UploadOpen_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                SourceIdentity_UEBACodec.instance.encode(ctx, value.source, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.expectedRevision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.rawPath);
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
                if (value.base === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                UploadBase_UEBACodec.instance.encode(ctx, value.base, buffer);
            }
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
                
                BinTools.writeI64(buffer, value.rawBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.messageCount);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.messageChain);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Completion_UEBACodec.instance.encode(ctx, value.completion, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.redacted);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Metadata_UEBACodec.instance.encode(ctx, value.metadata, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
            SourceIdentity_UEBACodec.instance.encode(ctx, value.source, writer);
            BinTools.writeI32(writer, value.expectedRevision);
            BinTools.writeString(writer, value.rawPath);
            if (value.base === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                UploadBase_UEBACodec.instance.encode(ctx, value.base, writer);
            }
            BinTools.writeString(writer, value.digest);
            BinTools.writeI64(writer, value.rawBytes);
            BinTools.writeI32(writer, value.messageCount);
            BinTools.writeString(writer, value.messageChain);
            Completion_UEBACodec.instance.encode(ctx, value.completion, writer);
            BinTools.writeBool(writer, value.redacted);
            Metadata_UEBACodec.instance.encode(ctx, value.metadata, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): UploadOpen {
        if (this !== UploadOpen_UEBACodec .lazyInstance.value) {
            return UploadOpen_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const source = SourceIdentity_UEBACodec.instance.decode(ctx, reader);
        const expectedRevision = BinTools.readI32(reader);
        const rawPath = BinTools.readString(reader);
        const base = (!BinTools.readBool(reader) ? undefined : UploadBase_UEBACodec.instance.decode(ctx, reader));
        const digest = BinTools.readString(reader);
        const rawBytes = BinTools.readI64(reader);
        const messageCount = BinTools.readI32(reader);
        const messageChain = BinTools.readString(reader);
        const completion = Completion_UEBACodec.instance.decode(ctx, reader);
        const redacted = BinTools.readBool(reader);
        const metadata = Metadata_UEBACodec.instance.decode(ctx, reader);
        return new UploadOpen(
            requestId,
            source,
            expectedRevision,
            rawPath,
            base,
            digest,
            rawBytes,
            messageCount,
            messageChain,
            completion,
            redacted,
            metadata,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadOpen_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadOpen_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadOpen'
    public baboonTypeIdentifier() {
        return UploadOpen_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UploadOpen_UEBACodec())
    public static get instance(): UploadOpen_UEBACodec {
        return UploadOpen_UEBACodec.lazyInstance.value
    }
}