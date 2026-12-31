import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class RiteInfo implements BaboonGeneratedLatest {
    private readonly _repositoryId: string;
    private readonly _id: string;
    private readonly _schedule: string;
    private readonly _promptPath: string;
    private readonly _modelId: string;
    private readonly _enabled: boolean;
    private readonly _revision: number;

    constructor(repositoryId: string, id: string, schedule: string, promptPath: string, modelId: string, enabled: boolean, revision: number) {
        this._repositoryId = repositoryId
        this._id = id
        this._schedule = schedule
        this._promptPath = promptPath
        this._modelId = modelId
        this._enabled = enabled
        this._revision = revision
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
    public get revision(): number {
        return this._revision;
    }

    public toJSON(): Record<string, unknown> {
        return {
            repositoryId: this._repositoryId,
            id: this._id,
            schedule: this._schedule,
            promptPath: this._promptPath,
            modelId: this._modelId,
            enabled: this._enabled,
            revision: this._revision
        };
    }

    public with(overrides: {repositoryId?: string; id?: string; schedule?: string; promptPath?: string; modelId?: string; enabled?: boolean; revision?: number}): RiteInfo {
        return new RiteInfo(
            'repositoryId' in overrides ? overrides.repositoryId! : this._repositoryId,
            'id' in overrides ? overrides.id! : this._id,
            'schedule' in overrides ? overrides.schedule! : this._schedule,
            'promptPath' in overrides ? overrides.promptPath! : this._promptPath,
            'modelId' in overrides ? overrides.modelId! : this._modelId,
            'enabled' in overrides ? overrides.enabled! : this._enabled,
            'revision' in overrides ? overrides.revision! : this._revision
        );
    }

    public static fromPlain(obj: {repositoryId: string; id: string; schedule: string; promptPath: string; modelId: string; enabled: boolean; revision: number}): RiteInfo {
        return new RiteInfo(
            obj.repositoryId,
            obj.id,
            obj.schedule,
            obj.promptPath,
            obj.modelId,
            obj.enabled,
            obj.revision
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RiteInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RiteInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RiteInfo'
    public baboonTypeIdentifier() {
        return RiteInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return RiteInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return RiteInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return RiteInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): RiteInfo_JsonCodec {
        return RiteInfo_JsonCodec.instance
    }
    public static binCodec(): RiteInfo_UEBACodec {
        return RiteInfo_UEBACodec.instance
    }
}

export class RiteInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RiteInfo): unknown {
        if (this !== RiteInfo_JsonCodec.lazyInstance.value) {
          return RiteInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "repositoryId": value.repositoryId,
            "id": value.id,
            "schedule": value.schedule,
            "promptPath": value.promptPath,
            "modelId": value.modelId,
            "enabled": value.enabled,
            "revision": value.revision,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RiteInfo {
        if (this !== RiteInfo_JsonCodec .lazyInstance.value) {
            return RiteInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RiteInfo (
            obj["repositoryId"] as string,
            obj["id"] as string,
            obj["schedule"] as string,
            obj["promptPath"] as string,
            obj["modelId"] as string,
            obj["enabled"] as boolean,
            BaboonJsonDecode.i32(obj["revision"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RiteInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RiteInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RiteInfo'
    public baboonTypeIdentifier() {
        return RiteInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RiteInfo_JsonCodec())
    public static get instance(): RiteInfo_JsonCodec {
        return RiteInfo_JsonCodec.lazyInstance.value
    }
}

export class RiteInfo_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RiteInfo, writer: BaboonBinWriter): void {
        if (this !== RiteInfo_UEBACodec.lazyInstance.value) {
            RiteInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI32(buffer, value.revision);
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
            BinTools.writeI32(writer, value.revision);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RiteInfo {
        if (this !== RiteInfo_UEBACodec .lazyInstance.value) {
            return RiteInfo_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const repositoryId = BinTools.readString(reader);
        const id = BinTools.readString(reader);
        const schedule = BinTools.readString(reader);
        const promptPath = BinTools.readString(reader);
        const modelId = BinTools.readString(reader);
        const enabled = BinTools.readBool(reader);
        const revision = BinTools.readI32(reader);
        return new RiteInfo(
            repositoryId,
            id,
            schedule,
            promptPath,
            modelId,
            enabled,
            revision,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RiteInfo_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RiteInfo_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RiteInfo'
    public baboonTypeIdentifier() {
        return RiteInfo_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RiteInfo_UEBACodec())
    public static get instance(): RiteInfo_UEBACodec {
        return RiteInfo_UEBACodec.lazyInstance.value
    }
}