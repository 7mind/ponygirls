import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class InviteInfo implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _groupId: string;
    private readonly _targetId: string;
    private readonly _expiresAt: string;

    constructor(id: string, groupId: string, targetId: string, expiresAt: string) {
        this._id = id
        this._groupId = groupId
        this._targetId = targetId
        this._expiresAt = expiresAt
    }

    public get id(): string {
        return this._id;
    }
    public get groupId(): string {
        return this._groupId;
    }
    public get targetId(): string {
        return this._targetId;
    }
    public get expiresAt(): string {
        return this._expiresAt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            groupId: this._groupId,
            targetId: this._targetId,
            expiresAt: this._expiresAt
        };
    }

    public with(overrides: {id?: string; groupId?: string; targetId?: string; expiresAt?: string}): InviteInfo {
        return new InviteInfo(
            'id' in overrides ? overrides.id! : this._id,
            'groupId' in overrides ? overrides.groupId! : this._groupId,
            'targetId' in overrides ? overrides.targetId! : this._targetId,
            'expiresAt' in overrides ? overrides.expiresAt! : this._expiresAt
        );
    }

    public static fromPlain(obj: {id: string; groupId: string; targetId: string; expiresAt: string}): InviteInfo {
        return new InviteInfo(
            obj.id,
            obj.groupId,
            obj.targetId,
            obj.expiresAt
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return InviteInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return InviteInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#InviteInfo'
    public baboonTypeIdentifier() {
        return InviteInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return InviteInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return InviteInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return InviteInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): InviteInfo_JsonCodec {
        return InviteInfo_JsonCodec.instance
    }
    public static binCodec(): InviteInfo_UEBACodec {
        return InviteInfo_UEBACodec.instance
    }
}

export class InviteInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: InviteInfo): unknown {
        if (this !== InviteInfo_JsonCodec.lazyInstance.value) {
          return InviteInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "groupId": value.groupId,
            "targetId": value.targetId,
            "expiresAt": value.expiresAt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): InviteInfo {
        if (this !== InviteInfo_JsonCodec .lazyInstance.value) {
            return InviteInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new InviteInfo (
            obj["id"] as string,
            obj["groupId"] as string,
            obj["targetId"] as string,
            obj["expiresAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return InviteInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return InviteInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#InviteInfo'
    public baboonTypeIdentifier() {
        return InviteInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InviteInfo_JsonCodec())
    public static get instance(): InviteInfo_JsonCodec {
        return InviteInfo_JsonCodec.lazyInstance.value
    }
}

export class InviteInfo_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: InviteInfo, writer: BaboonBinWriter): void {
        if (this !== InviteInfo_UEBACodec.lazyInstance.value) {
            InviteInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeUuid(buffer, value.groupId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.targetId);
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
                BinTools.writeString(buffer, value.expiresAt);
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
            BinTools.writeUuid(writer, value.groupId);
            BinTools.writeString(writer, value.targetId);
            BinTools.writeString(writer, value.expiresAt);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): InviteInfo {
        if (this !== InviteInfo_UEBACodec .lazyInstance.value) {
            return InviteInfo_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readUuid(reader);
        const groupId = BinTools.readUuid(reader);
        const targetId = BinTools.readString(reader);
        const expiresAt = BinTools.readString(reader);
        return new InviteInfo(
            id,
            groupId,
            targetId,
            expiresAt,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return InviteInfo_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return InviteInfo_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#InviteInfo'
    public baboonTypeIdentifier() {
        return InviteInfo_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InviteInfo_UEBACodec())
    public static get instance(): InviteInfo_UEBACodec {
        return InviteInfo_UEBACodec.lazyInstance.value
    }
}