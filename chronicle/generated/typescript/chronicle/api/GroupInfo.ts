import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class GroupInfo implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _name: string;
    private readonly _ownerId: string;
    private readonly _members: Array<string>;

    constructor(id: string, name: string, ownerId: string, members: Array<string>) {
        this._id = id
        this._name = name
        this._ownerId = ownerId
        this._members = members
    }

    public get id(): string {
        return this._id;
    }
    public get name(): string {
        return this._name;
    }
    public get ownerId(): string {
        return this._ownerId;
    }
    public get members(): Array<string> {
        return this._members;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            name: this._name,
            ownerId: this._ownerId,
            members: this._members
        };
    }

    public with(overrides: {id?: string; name?: string; ownerId?: string; members?: Array<string>}): GroupInfo {
        return new GroupInfo(
            'id' in overrides ? overrides.id! : this._id,
            'name' in overrides ? overrides.name! : this._name,
            'ownerId' in overrides ? overrides.ownerId! : this._ownerId,
            'members' in overrides ? overrides.members! : this._members
        );
    }

    public static fromPlain(obj: {id: string; name: string; ownerId: string; members: Array<string>}): GroupInfo {
        return new GroupInfo(
            obj.id,
            obj.name,
            obj.ownerId,
            obj.members
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return GroupInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return GroupInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#GroupInfo'
    public baboonTypeIdentifier() {
        return GroupInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return GroupInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return GroupInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return GroupInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): GroupInfo_JsonCodec {
        return GroupInfo_JsonCodec.instance
    }
    public static binCodec(): GroupInfo_UEBACodec {
        return GroupInfo_UEBACodec.instance
    }
}

export class GroupInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: GroupInfo): unknown {
        if (this !== GroupInfo_JsonCodec.lazyInstance.value) {
          return GroupInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "name": value.name,
            "ownerId": value.ownerId,
            "members": Array.from(value.members),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): GroupInfo {
        if (this !== GroupInfo_JsonCodec .lazyInstance.value) {
            return GroupInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new GroupInfo (
            obj["id"] as string,
            obj["name"] as string,
            obj["ownerId"] as string,
            (obj["members"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return GroupInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return GroupInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#GroupInfo'
    public baboonTypeIdentifier() {
        return GroupInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GroupInfo_JsonCodec())
    public static get instance(): GroupInfo_JsonCodec {
        return GroupInfo_JsonCodec.lazyInstance.value
    }
}

export class GroupInfo_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: GroupInfo, writer: BaboonBinWriter): void {
        if (this !== GroupInfo_UEBACodec.lazyInstance.value) {
            GroupInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.id);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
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
                BinTools.writeString(buffer, value.ownerId);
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
                BinTools.writeI32(buffer, Array.from(value.members).length);
            for (const item of value.members) {
                BinTools.writeString(buffer, item);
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
            BinTools.writeUuid(writer, value.id);
            BinTools.writeString(writer, value.name);
            BinTools.writeString(writer, value.ownerId);
            BinTools.writeI32(writer, Array.from(value.members).length);
            for (const item of value.members) {
                BinTools.writeString(writer, item);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): GroupInfo {
        if (this !== GroupInfo_UEBACodec .lazyInstance.value) {
            return GroupInfo_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readUuid(reader);
        const name = BinTools.readString(reader);
        const ownerId = BinTools.readString(reader);
        const members = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new GroupInfo(
            id,
            name,
            ownerId,
            members,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return GroupInfo_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return GroupInfo_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#GroupInfo'
    public baboonTypeIdentifier() {
        return GroupInfo_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GroupInfo_UEBACodec())
    public static get instance(): GroupInfo_UEBACodec {
        return GroupInfo_UEBACodec.lazyInstance.value
    }
}