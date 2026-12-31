import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class IngestReceipt implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _sessionId: string;
    private readonly _revision: number;
    private readonly _jobId: string;

    constructor(requestId: string, sessionId: string, revision: number, jobId: string) {
        this._requestId = requestId
        this._sessionId = sessionId
        this._revision = revision
        this._jobId = jobId
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get sessionId(): string {
        return this._sessionId;
    }
    public get revision(): number {
        return this._revision;
    }
    public get jobId(): string {
        return this._jobId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            sessionId: this._sessionId,
            revision: this._revision,
            jobId: this._jobId
        };
    }

    public with(overrides: {requestId?: string; sessionId?: string; revision?: number; jobId?: string}): IngestReceipt {
        return new IngestReceipt(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'revision' in overrides ? overrides.revision! : this._revision,
            'jobId' in overrides ? overrides.jobId! : this._jobId
        );
    }

    public static fromPlain(obj: {requestId: string; sessionId: string; revision: number; jobId: string}): IngestReceipt {
        return new IngestReceipt(
            obj.requestId,
            obj.sessionId,
            obj.revision,
            obj.jobId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IngestReceipt.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IngestReceipt.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IngestReceipt'
    public baboonTypeIdentifier() {
        return IngestReceipt.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return IngestReceipt.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return IngestReceipt.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return IngestReceipt.BaboonMinReaderVersions
    }
    public static jsonCodec(): IngestReceipt_JsonCodec {
        return IngestReceipt_JsonCodec.instance
    }
    public static binCodec(): IngestReceipt_UEBACodec {
        return IngestReceipt_UEBACodec.instance
    }
}

export class IngestReceipt_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IngestReceipt): unknown {
        if (this !== IngestReceipt_JsonCodec.lazyInstance.value) {
          return IngestReceipt_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "sessionId": value.sessionId,
            "revision": value.revision,
            "jobId": value.jobId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IngestReceipt {
        if (this !== IngestReceipt_JsonCodec .lazyInstance.value) {
            return IngestReceipt_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IngestReceipt (
            obj["requestId"] as string,
            obj["sessionId"] as string,
            BaboonJsonDecode.i32(obj["revision"]),
            obj["jobId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IngestReceipt_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IngestReceipt_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IngestReceipt'
    public baboonTypeIdentifier() {
        return IngestReceipt_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IngestReceipt_JsonCodec())
    public static get instance(): IngestReceipt_JsonCodec {
        return IngestReceipt_JsonCodec.lazyInstance.value
    }
}

export class IngestReceipt_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IngestReceipt, writer: BaboonBinWriter): void {
        if (this !== IngestReceipt_UEBACodec.lazyInstance.value) {
            IngestReceipt_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeUuid(buffer, value.sessionId);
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
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.jobId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
            BinTools.writeUuid(writer, value.sessionId);
            BinTools.writeI32(writer, value.revision);
            BinTools.writeUuid(writer, value.jobId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IngestReceipt {
        if (this !== IngestReceipt_UEBACodec .lazyInstance.value) {
            return IngestReceipt_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const sessionId = BinTools.readUuid(reader);
        const revision = BinTools.readI32(reader);
        const jobId = BinTools.readUuid(reader);
        return new IngestReceipt(
            requestId,
            sessionId,
            revision,
            jobId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IngestReceipt_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IngestReceipt_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IngestReceipt'
    public baboonTypeIdentifier() {
        return IngestReceipt_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IngestReceipt_UEBACodec())
    public static get instance(): IngestReceipt_UEBACodec {
        return IngestReceipt_UEBACodec.lazyInstance.value
    }
}