import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class SaveRiteRequest implements BaboonGeneratedLatest {
    private readonly _repositoryId: string;
    private readonly _id: string;
    private readonly _schedule: string;
    private readonly _promptPath: string;
    private readonly _modelId: string;
    private readonly _enabled: boolean;
    private readonly _expectedRevision: number;

    constructor(repositoryId: string, id: string, schedule: string, promptPath: string, modelId: string, enabled: boolean, expectedRevision: number) {
        this._repositoryId = repositoryId
        this._id = id
        this._schedule = schedule
        this._promptPath = promptPath
        this._modelId = modelId
        this._enabled = enabled
        this._expectedRevision = expectedRevision
    }

    public get repositoryId(): string {
        return this._repositoryId;
    }
    public get id(): string {
        return this._id;
    }
    public get schedule(): string {
        return this._schedule;
    }
    public get promptPath(): string {
        return this._promptPath;
    }
    public get modelId(): string {
        return this._modelId;
    }
    public get enabled(): boolean {
        return this._enabled;
    }
    public get expectedRevision(): number {
        return this._expectedRevision;
    }

    public toJSON(): Record<string, unknown> {
        return {
            repositoryId: this._repositoryId,
            id: this._id,
            schedule: this._schedule,
            promptPath: this._promptPath,
            modelId: this._modelId,
            enabled: this._enabled,
            expectedRevision: this._expectedRevision
        };
    }

    public with(overrides: {repositoryId?: string; id?: string; schedule?: string; promptPath?: string; modelId?: string; enabled?: boolean; expectedRevision?: number}): SaveRiteRequest {
        return new SaveRiteRequest(
            'repositoryId' in overrides ? overrides.repositoryId! : this._repositoryId,
            'id' in overrides ? overrides.id! : this._id,
            'schedule' in overrides ? overrides.schedule! : this._schedule,
            'promptPath' in overrides ? overrides.promptPath! : this._promptPath,
            'modelId' in overrides ? overrides.modelId! : this._modelId,
            'enabled' in overrides ? overrides.enabled! : this._enabled,
            'expectedRevision' in overrides ? overrides.expectedRevision! : this._expectedRevision
        );
    }

    public static fromPlain(obj: {repositoryId: string; id: string; schedule: string; promptPath: string; modelId: string; enabled: boolean; expectedRevision: number}): SaveRiteRequest {
        return new SaveRiteRequest(
            obj.repositoryId,
            obj.id,
            obj.schedule,
            obj.promptPath,
            obj.modelId,
            obj.enabled,
            obj.expectedRevision
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SaveRiteRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return SaveRiteRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#SaveRiteRequest'
    public baboonTypeIdentifier() {
        return SaveRiteRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return SaveRiteRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return SaveRiteRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return SaveRiteRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SaveRiteRequest_JsonCodec {
        return SaveRiteRequest_JsonCodec.instance
    }
    public static binCodec(): SaveRiteRequest_UEBACodec {
        return SaveRiteRequest_UEBACodec.instance
    }
}

export class SaveRiteRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SaveRiteRequest): unknown {
        if (this !== SaveRiteRequest_JsonCodec.lazyInstance.value) {
          return SaveRiteRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "repositoryId": value.repositoryId,
            "id": value.id,
            "schedule": value.schedule,
            "promptPath": value.promptPath,
            "modelId": value.modelId,
            "enabled": value.enabled,
            "expectedRevision": value.expectedRevision,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SaveRiteRequest {
        if (this !== SaveRiteRequest_JsonCodec .lazyInstance.value) {
            return SaveRiteRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SaveRiteRequest (
            obj["repositoryId"] as string,
            obj["id"] as string,
            obj["schedule"] as string,
            obj["promptPath"] as string,
            obj["modelId"] as string,
            obj["enabled"] as boolean,
            BaboonJsonDecode.i32(obj["expectedRevision"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SaveRiteRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return SaveRiteRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#SaveRiteRequest'
    public baboonTypeIdentifier() {
        return SaveRiteRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SaveRiteRequest_JsonCodec())
    public static get instance(): SaveRiteRequest_JsonCodec {
        return SaveRiteRequest_JsonCodec.lazyInstance.value
    }
}

export class SaveRiteRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SaveRiteRequest, writer: BaboonBinWriter): void {
        if (this !== SaveRiteRequest_UEBACodec.lazyInstance.value) {
            SaveRiteRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.repositoryId);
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
                BinTools.writeString(buffer, value.schedule);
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
                BinTools.writeString(buffer, value.promptPath);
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
                BinTools.writeString(buffer, value.modelId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.enabled);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.expectedRevision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.repositoryId);
            BinTools.writeString(writer, value.id);
            BinTools.writeString(writer, value.schedule);
            BinTools.writeString(writer, value.promptPath);
            BinTools.writeString(writer, value.modelId);
            BinTools.writeBool(writer, value.enabled);
            BinTools.writeI32(writer, value.expectedRevision);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SaveRiteRequest {
        if (this !== SaveRiteRequest_UEBACodec .lazyInstance.value) {
            return SaveRiteRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const repositoryId = BinTools.readString(reader);
        const id = BinTools.readString(reader);
        const schedule = BinTools.readString(reader);
        const promptPath = BinTools.readString(reader);
        const modelId = BinTools.readString(reader);
        const enabled = BinTools.readBool(reader);
        const expectedRevision = BinTools.readI32(reader);
        return new SaveRiteRequest(
            repositoryId,
            id,
            schedule,
            promptPath,
            modelId,
            enabled,
            expectedRevision,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SaveRiteRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return SaveRiteRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#SaveRiteRequest'
    public baboonTypeIdentifier() {
        return SaveRiteRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SaveRiteRequest_UEBACodec())
    public static get instance(): SaveRiteRequest_UEBACodec {
        return SaveRiteRequest_UEBACodec.lazyInstance.value
    }
}