import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Completion, Completion_JsonCodec, Completion_UEBACodec} from './Completion.js'
import {Message, Message_JsonCodec, Message_UEBACodec} from './Message.js'
import {Metadata, Metadata_JsonCodec, Metadata_UEBACodec} from './Metadata.js'
import {RawFile, RawFile_JsonCodec, RawFile_UEBACodec} from './RawFile.js'
import {SourceIdentity, SourceIdentity_JsonCodec, SourceIdentity_UEBACodec} from './SourceIdentity.js'

export class IngestRequest implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _source: SourceIdentity;
    private readonly _expectedRevision: number;
    private readonly _digest: string;
    private readonly _completion: Completion;
    private readonly _redacted: boolean;
    private readonly _metadata: Metadata;
    private readonly _messages: Array<Message>;
    private readonly _files: Array<RawFile>;

    constructor(requestId: string, source: SourceIdentity, expectedRevision: number, digest: string, completion: Completion, redacted: boolean, metadata: Metadata, messages: Array<Message>, files: Array<RawFile>) {
        this._requestId = requestId
        this._source = source
        this._expectedRevision = expectedRevision
        this._digest = digest
        this._completion = completion
        this._redacted = redacted
        this._metadata = metadata
        this._messages = messages
        this._files = files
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
    public get digest(): string {
        return this._digest;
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
    public get messages(): Array<Message> {
        return this._messages;
    }
    public get files(): Array<RawFile> {
        return this._files;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            source: this._source,
            expectedRevision: this._expectedRevision,
            digest: this._digest,
            completion: this._completion,
            redacted: this._redacted,
            metadata: this._metadata,
            messages: this._messages,
            files: this._files
        };
    }

    public with(overrides: {requestId?: string; source?: SourceIdentity; expectedRevision?: number; digest?: string; completion?: Completion; redacted?: boolean; metadata?: Metadata; messages?: Array<Message>; files?: Array<RawFile>}): IngestRequest {
        return new IngestRequest(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'source' in overrides ? overrides.source! : this._source,
            'expectedRevision' in overrides ? overrides.expectedRevision! : this._expectedRevision,
            'digest' in overrides ? overrides.digest! : this._digest,
            'completion' in overrides ? overrides.completion! : this._completion,
            'redacted' in overrides ? overrides.redacted! : this._redacted,
            'metadata' in overrides ? overrides.metadata! : this._metadata,
            'messages' in overrides ? overrides.messages! : this._messages,
            'files' in overrides ? overrides.files! : this._files
        );
    }

    public static fromPlain(obj: {requestId: string; source: SourceIdentity; expectedRevision: number; digest: string; completion: Completion; redacted: boolean; metadata: Metadata; messages: Array<Message>; files: Array<RawFile>}): IngestRequest {
        return new IngestRequest(
            obj.requestId,
            obj.source,
            obj.expectedRevision,
            obj.digest,
            obj.completion,
            obj.redacted,
            obj.metadata,
            obj.messages,
            obj.files
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IngestRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IngestRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IngestRequest'
    public baboonTypeIdentifier() {
        return IngestRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return IngestRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return IngestRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return IngestRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): IngestRequest_JsonCodec {
        return IngestRequest_JsonCodec.instance
    }
    public static binCodec(): IngestRequest_UEBACodec {
        return IngestRequest_UEBACodec.instance
    }
}

export class IngestRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IngestRequest): unknown {
        if (this !== IngestRequest_JsonCodec.lazyInstance.value) {
          return IngestRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "source": SourceIdentity_JsonCodec.instance.encode(BaboonCodecContext.Default, value.source),
            "expectedRevision": value.expectedRevision,
            "digest": value.digest,
            "completion": Completion_JsonCodec.instance.encode(BaboonCodecContext.Default, value.completion),
            "redacted": value.redacted,
            "metadata": Metadata_JsonCodec.instance.encode(BaboonCodecContext.Default, value.metadata),
            "messages": Array.from(value.messages).map(item => Message_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "files": Array.from(value.files).map(item => RawFile_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IngestRequest {
        if (this !== IngestRequest_JsonCodec .lazyInstance.value) {
            return IngestRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IngestRequest (
            obj["requestId"] as string,
            SourceIdentity_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["source"]),
            BaboonJsonDecode.i32(obj["expectedRevision"]),
            obj["digest"] as string,
            Completion_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["completion"]),
            obj["redacted"] as boolean,
            Metadata_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["metadata"]),
            (obj["messages"] as unknown[]).map(item => Message_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["files"] as unknown[]).map(item => RawFile_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IngestRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IngestRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IngestRequest'
    public baboonTypeIdentifier() {
        return IngestRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IngestRequest_JsonCodec())
    public static get instance(): IngestRequest_JsonCodec {
        return IngestRequest_JsonCodec.lazyInstance.value
    }
}

export class IngestRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IngestRequest, writer: BaboonBinWriter): void {
        if (this !== IngestRequest_UEBACodec.lazyInstance.value) {
            IngestRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.digest);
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
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.messages).length);
            for (const item of value.messages) {
                Message_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.files).length);
            for (const item of value.files) {
                RawFile_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeUuid(writer, value.requestId);
            SourceIdentity_UEBACodec.instance.encode(ctx, value.source, writer);
            BinTools.writeI32(writer, value.expectedRevision);
            BinTools.writeString(writer, value.digest);
            Completion_UEBACodec.instance.encode(ctx, value.completion, writer);
            BinTools.writeBool(writer, value.redacted);
            Metadata_UEBACodec.instance.encode(ctx, value.metadata, writer);
            BinTools.writeI32(writer, Array.from(value.messages).length);
            for (const item of value.messages) {
                Message_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.files).length);
            for (const item of value.files) {
                RawFile_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IngestRequest {
        if (this !== IngestRequest_UEBACodec .lazyInstance.value) {
            return IngestRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const source = SourceIdentity_UEBACodec.instance.decode(ctx, reader);
        const expectedRevision = BinTools.readI32(reader);
        const digest = BinTools.readString(reader);
        const completion = Completion_UEBACodec.instance.decode(ctx, reader);
        const redacted = BinTools.readBool(reader);
        const metadata = Metadata_UEBACodec.instance.decode(ctx, reader);
        const messages = Array.from({ length: BinTools.readCount(reader) }, () => Message_UEBACodec.instance.decode(ctx, reader));
        const files = Array.from({ length: BinTools.readCount(reader) }, () => RawFile_UEBACodec.instance.decode(ctx, reader));
        return new IngestRequest(
            requestId,
            source,
            expectedRevision,
            digest,
            completion,
            redacted,
            metadata,
            messages,
            files,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IngestRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IngestRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IngestRequest'
    public baboonTypeIdentifier() {
        return IngestRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IngestRequest_UEBACodec())
    public static get instance(): IngestRequest_UEBACodec {
        return IngestRequest_UEBACodec.lazyInstance.value
    }
}