import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ItemStatus, ItemStatus_JsonCodec, ItemStatus_UEBACodec} from './ItemStatus.js'

export class Summary implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _revision: number;
    private readonly _status: ItemStatus;
    private readonly _title: string;
    private readonly _updatedAt: string;
    private readonly _sessionId: string;
    private readonly _createdAt: string;

    constructor(id: string, revision: number, status: ItemStatus, title: string, updatedAt: string, sessionId: string, createdAt: string) {
        this._id = id
        this._revision = revision
        this._status = status
        this._title = title
        this._updatedAt = updatedAt
        this._sessionId = sessionId
        this._createdAt = createdAt
    }

    public get id(): string {
        return this._id;
    }
    public get revision(): number {
        return this._revision;
    }
    public get status(): ItemStatus {
        return this._status;
    }
    public get title(): string {
        return this._title;
    }
    public get updatedAt(): string {
        return this._updatedAt;
    }
    public get sessionId(): string {
        return this._sessionId;
    }
    public get createdAt(): string {
        return this._createdAt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            revision: this._revision,
            status: this._status,
            title: this._title,
            updatedAt: this._updatedAt,
            sessionId: this._sessionId,
            createdAt: this._createdAt
        };
    }

    public with(overrides: {id?: string; revision?: number; status?: ItemStatus; title?: string; updatedAt?: string; sessionId?: string; createdAt?: string}): Summary {
        return new Summary(
            'id' in overrides ? overrides.id! : this._id,
            'revision' in overrides ? overrides.revision! : this._revision,
            'status' in overrides ? overrides.status! : this._status,
            'title' in overrides ? overrides.title! : this._title,
            'updatedAt' in overrides ? overrides.updatedAt! : this._updatedAt,
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'createdAt' in overrides ? overrides.createdAt! : this._createdAt
        );
    }

    public static fromPlain(obj: {id: string; revision: number; status: ItemStatus; title: string; updatedAt: string; sessionId: string; createdAt: string}): Summary {
        return new Summary(
            obj.id,
            obj.revision,
            obj.status,
            obj.title,
            obj.updatedAt,
            obj.sessionId,
            obj.createdAt
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Summary.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Summary.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Summary'
    public baboonTypeIdentifier() {
        return Summary.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Summary.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Summary.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Summary.BaboonMinReaderVersions
    }
    public static jsonCodec(): Summary_JsonCodec {
        return Summary_JsonCodec.instance
    }
    public static binCodec(): Summary_UEBACodec {
        return Summary_UEBACodec.instance
    }
}

export class Summary_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Summary): unknown {
        if (this !== Summary_JsonCodec.lazyInstance.value) {
          return Summary_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "revision": value.revision,
            "status": ItemStatus_JsonCodec.instance.encode(BaboonCodecContext.Default, value.status),
            "title": value.title,
            "updatedAt": value.updatedAt,
            "sessionId": value.sessionId,
            "createdAt": value.createdAt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Summary {
        if (this !== Summary_JsonCodec .lazyInstance.value) {
            return Summary_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Summary (
            obj["id"] as string,
            BaboonJsonDecode.i32(obj["revision"]),
            ItemStatus_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["status"]),
            obj["title"] as string,
            obj["updatedAt"] as string,
            obj["sessionId"] as string,
            obj["createdAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Summary_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Summary_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Summary'
    public baboonTypeIdentifier() {
        return Summary_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Summary_JsonCodec())
    public static get instance(): Summary_JsonCodec {
        return Summary_JsonCodec.lazyInstance.value
    }
}

export class Summary_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Summary, writer: BaboonBinWriter): void {
        if (this !== Summary_UEBACodec.lazyInstance.value) {
            Summary_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI32(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                ItemStatus_UEBACodec.instance.encode(ctx, value.status, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.title);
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
                BinTools.writeString(buffer, value.updatedAt);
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
                BinTools.writeString(buffer, value.sessionId);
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.id);
            BinTools.writeI32(writer, value.revision);
            ItemStatus_UEBACodec.instance.encode(ctx, value.status, writer);
            BinTools.writeString(writer, value.title);
            BinTools.writeString(writer, value.updatedAt);
            BinTools.writeString(writer, value.sessionId);
            BinTools.writeString(writer, value.createdAt);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Summary {
        if (this !== Summary_UEBACodec .lazyInstance.value) {
            return Summary_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const revision = BinTools.readI32(reader);
        const status = ItemStatus_UEBACodec.instance.decode(ctx, reader);
        const title = BinTools.readString(reader);
        const updatedAt = BinTools.readString(reader);
        const sessionId = BinTools.readString(reader);
        const createdAt = BinTools.readString(reader);
        return new Summary(
            id,
            revision,
            status,
            title,
            updatedAt,
            sessionId,
            createdAt,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Summary_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Summary_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Summary'
    public baboonTypeIdentifier() {
        return Summary_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Summary_UEBACodec())
    public static get instance(): Summary_UEBACodec {
        return Summary_UEBACodec.lazyInstance.value
    }
}