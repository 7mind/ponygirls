import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {GroupInfo, GroupInfo_JsonCodec, GroupInfo_UEBACodec} from './GroupInfo.js'
import {InviteInfo, InviteInfo_JsonCodec, InviteInfo_UEBACodec} from './InviteInfo.js'

export class GroupsResult implements BaboonGeneratedLatest {
    private readonly _groups: Array<GroupInfo>;
    private readonly _invitations: Array<InviteInfo>;

    constructor(groups: Array<GroupInfo>, invitations: Array<InviteInfo>) {
        this._groups = groups
        this._invitations = invitations
    }

    public get groups(): Array<GroupInfo> {
        return this._groups;
    }
    public get invitations(): Array<InviteInfo> {
        return this._invitations;
    }

    public toJSON(): Record<string, unknown> {
        return {
            groups: this._groups,
            invitations: this._invitations
        };
    }

    public with(overrides: {groups?: Array<GroupInfo>; invitations?: Array<InviteInfo>}): GroupsResult {
        return new GroupsResult(
            'groups' in overrides ? overrides.groups! : this._groups,
            'invitations' in overrides ? overrides.invitations! : this._invitations
        );
    }

    public static fromPlain(obj: {groups: Array<GroupInfo>; invitations: Array<InviteInfo>}): GroupsResult {
        return new GroupsResult(
            obj.groups,
            obj.invitations
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return GroupsResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return GroupsResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#GroupsResult'
    public baboonTypeIdentifier() {
        return GroupsResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return GroupsResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return GroupsResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return GroupsResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): GroupsResult_JsonCodec {
        return GroupsResult_JsonCodec.instance
    }
    public static binCodec(): GroupsResult_UEBACodec {
        return GroupsResult_UEBACodec.instance
    }
}

export class GroupsResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: GroupsResult): unknown {
        if (this !== GroupsResult_JsonCodec.lazyInstance.value) {
          return GroupsResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "groups": Array.from(value.groups).map(item => GroupInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "invitations": Array.from(value.invitations).map(item => InviteInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): GroupsResult {
        if (this !== GroupsResult_JsonCodec .lazyInstance.value) {
            return GroupsResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new GroupsResult (
            (obj["groups"] as unknown[]).map(item => GroupInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["invitations"] as unknown[]).map(item => InviteInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return GroupsResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return GroupsResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#GroupsResult'
    public baboonTypeIdentifier() {
        return GroupsResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GroupsResult_JsonCodec())
    public static get instance(): GroupsResult_JsonCodec {
        return GroupsResult_JsonCodec.lazyInstance.value
    }
}

export class GroupsResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: GroupsResult, writer: BaboonBinWriter): void {
        if (this !== GroupsResult_UEBACodec.lazyInstance.value) {
            GroupsResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.groups).length);
            for (const item of value.groups) {
                GroupInfo_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.invitations).length);
            for (const item of value.invitations) {
                InviteInfo_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, Array.from(value.groups).length);
            for (const item of value.groups) {
                GroupInfo_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.invitations).length);
            for (const item of value.invitations) {
                InviteInfo_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): GroupsResult {
        if (this !== GroupsResult_UEBACodec .lazyInstance.value) {
            return GroupsResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const groups = Array.from({ length: BinTools.readCount(reader) }, () => GroupInfo_UEBACodec.instance.decode(ctx, reader));
        const invitations = Array.from({ length: BinTools.readCount(reader) }, () => InviteInfo_UEBACodec.instance.decode(ctx, reader));
        return new GroupsResult(
            groups,
            invitations,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return GroupsResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return GroupsResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#GroupsResult'
    public baboonTypeIdentifier() {
        return GroupsResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GroupsResult_UEBACodec())
    public static get instance(): GroupsResult_UEBACodec {
        return GroupsResult_UEBACodec.lazyInstance.value
    }
}