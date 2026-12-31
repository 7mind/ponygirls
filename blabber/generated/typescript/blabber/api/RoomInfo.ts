import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class RoomInfo implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _topic: string;
    private readonly _retentionDays: number;
    private readonly _lastSeq: number;
    private readonly _createdBy: string;
    private readonly _createdAt: string;
    private readonly _archivedAt: string | undefined;
    private readonly _archivedBy: string | undefined;

    constructor(id: string, topic: string, retentionDays: number, lastSeq: number, createdBy: string, createdAt: string, archivedAt: string | undefined, archivedBy: string | undefined) {
        this._id = id
        this._topic = topic
        this._retentionDays = retentionDays
        this._lastSeq = lastSeq
        this._createdBy = createdBy
        this._createdAt = createdAt
        this._archivedAt = archivedAt
        this._archivedBy = archivedBy
    }

    public get id(): string {
        return this._id;
    }
    public get topic(): string {
        return this._topic;
    }
    public get retentionDays(): number {
        return this._retentionDays;
    }
    public get lastSeq(): number {
        return this._lastSeq;
    }
    public get createdBy(): string {
        return this._createdBy;
    }
    public get createdAt(): string {
        return this._createdAt;
    }
    public get archivedAt(): string | undefined {
        return this._archivedAt;
    }
    public get archivedBy(): string | undefined {
        return this._archivedBy;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            topic: this._topic,
            retentionDays: this._retentionDays,
            lastSeq: this._lastSeq,
            createdBy: this._createdBy,
            createdAt: this._createdAt,
            archivedAt: this._archivedAt !== undefined ? this._archivedAt : undefined,
            archivedBy: this._archivedBy !== undefined ? this._archivedBy : undefined
        };
    }

    public with(overrides: {id?: string; topic?: string; retentionDays?: number; lastSeq?: number; createdBy?: string; createdAt?: string; archivedAt?: string | undefined; archivedBy?: string | undefined}): RoomInfo {
        return new RoomInfo(
            'id' in overrides ? overrides.id! : this._id,
            'topic' in overrides ? overrides.topic! : this._topic,
            'retentionDays' in overrides ? overrides.retentionDays! : this._retentionDays,
            'lastSeq' in overrides ? overrides.lastSeq! : this._lastSeq,
            'createdBy' in overrides ? overrides.createdBy! : this._createdBy,
            'createdAt' in overrides ? overrides.createdAt! : this._createdAt,
            'archivedAt' in overrides ? overrides.archivedAt! : this._archivedAt,
            'archivedBy' in overrides ? overrides.archivedBy! : this._archivedBy
        );
    }

    public static fromPlain(obj: {id: string; topic: string; retentionDays: number; lastSeq: number; createdBy: string; createdAt: string; archivedAt: string | undefined; archivedBy: string | undefined}): RoomInfo {
        return new RoomInfo(
            obj.id,
            obj.topic,
            obj.retentionDays,
            obj.lastSeq,
            obj.createdBy,
            obj.createdAt,
            obj.archivedAt,
            obj.archivedBy
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RoomInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RoomInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RoomInfo'
    public baboonTypeIdentifier() {
        return RoomInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return RoomInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return RoomInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return RoomInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): RoomInfo_JsonCodec {
        return RoomInfo_JsonCodec.instance
    }
    public static binCodec(): RoomInfo_UEBACodec {
        return RoomInfo_UEBACodec.instance
    }
}

export class RoomInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RoomInfo): unknown {
        if (this !== RoomInfo_JsonCodec.lazyInstance.value) {
          return RoomInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "topic": value.topic,
            "retentionDays": value.retentionDays,
            "lastSeq": value.lastSeq,
            "createdBy": value.createdBy,
            "createdAt": value.createdAt,
            "archivedAt": value.archivedAt === undefined ? null : value.archivedAt,
            "archivedBy": value.archivedBy === undefined ? null : value.archivedBy,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RoomInfo {
        if (this !== RoomInfo_JsonCodec .lazyInstance.value) {
            return RoomInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RoomInfo (
            obj["id"] as string,
            obj["topic"] as string,
            BaboonJsonDecode.i32(obj["retentionDays"]),
            BaboonJsonDecode.i32(obj["lastSeq"]),
            obj["createdBy"] as string,
            obj["createdAt"] as string,
            obj["archivedAt"] === undefined || obj["archivedAt"] === null ? undefined : obj["archivedAt"] === undefined || obj["archivedAt"] === null ? undefined : obj["archivedAt"] as string,
            obj["archivedBy"] === undefined || obj["archivedBy"] === null ? undefined : obj["archivedBy"] === undefined || obj["archivedBy"] === null ? undefined : obj["archivedBy"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RoomInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RoomInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RoomInfo'
    public baboonTypeIdentifier() {
        return RoomInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RoomInfo_JsonCodec())
    public static get instance(): RoomInfo_JsonCodec {
        return RoomInfo_JsonCodec.lazyInstance.value
    }
}

export class RoomInfo_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RoomInfo, writer: BaboonBinWriter): void {
        if (this !== RoomInfo_UEBACodec.lazyInstance.value) {
            RoomInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.topic);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.retentionDays);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.lastSeq);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.createdBy);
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
                BinTools.writeString(buffer, value.createdAt);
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
                if (value.archivedAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.archivedAt);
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
                if (value.archivedBy === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.archivedBy);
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
            BinTools.writeString(writer, value.id);
            BinTools.writeString(writer, value.topic);
            BinTools.writeI32(writer, value.retentionDays);
            BinTools.writeI32(writer, value.lastSeq);
            BinTools.writeString(writer, value.createdBy);
            BinTools.writeString(writer, value.createdAt);
            if (value.archivedAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.archivedAt);
            }
            if (value.archivedBy === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.archivedBy);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RoomInfo {
        if (this !== RoomInfo_UEBACodec .lazyInstance.value) {
            return RoomInfo_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const topic = BinTools.readString(reader);
        const retentionDays = BinTools.readI32(reader);
        const lastSeq = BinTools.readI32(reader);
        const createdBy = BinTools.readString(reader);
        const createdAt = BinTools.readString(reader);
        const archivedAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const archivedBy = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new RoomInfo(
            id,
            topic,
            retentionDays,
            lastSeq,
            createdBy,
            createdAt,
            archivedAt,
            archivedBy,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RoomInfo_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RoomInfo_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RoomInfo'
    public baboonTypeIdentifier() {
        return RoomInfo_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RoomInfo_UEBACodec())
    public static get instance(): RoomInfo_UEBACodec {
        return RoomInfo_UEBACodec.lazyInstance.value
    }
}