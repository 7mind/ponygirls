import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {IndexingUser, IndexingUser_JsonCodec, IndexingUser_UEBACodec} from './IndexingUser.js'

export class IndexingUsers implements BaboonGeneratedLatest {
    private readonly _users: Array<IndexingUser>;

    constructor(users: Array<IndexingUser>) {
        this._users = users
    }

    public get users(): Array<IndexingUser> {
        return this._users;
    }

    public toJSON(): Record<string, unknown> {
        return {
            users: this._users
        };
    }

    public with(overrides: {users?: Array<IndexingUser>}): IndexingUsers {
        return new IndexingUsers(
            'users' in overrides ? overrides.users! : this._users
        );
    }

    public static fromPlain(obj: {users: Array<IndexingUser>}): IndexingUsers {
        return new IndexingUsers(
            obj.users
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexingUsers.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IndexingUsers.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IndexingUsers'
    public baboonTypeIdentifier() {
        return IndexingUsers.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return IndexingUsers.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return IndexingUsers.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return IndexingUsers.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingUsers_JsonCodec {
        return IndexingUsers_JsonCodec.instance
    }
    public static binCodec(): IndexingUsers_UEBACodec {
        return IndexingUsers_UEBACodec.instance
    }
}

export class IndexingUsers_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingUsers): unknown {
        if (this !== IndexingUsers_JsonCodec.lazyInstance.value) {
          return IndexingUsers_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "users": Array.from(value.users).map(item => IndexingUser_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingUsers {
        if (this !== IndexingUsers_JsonCodec .lazyInstance.value) {
            return IndexingUsers_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingUsers (
            (obj["users"] as unknown[]).map(item => IndexingUser_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexingUsers_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IndexingUsers_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IndexingUsers'
    public baboonTypeIdentifier() {
        return IndexingUsers_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingUsers_JsonCodec())
    public static get instance(): IndexingUsers_JsonCodec {
        return IndexingUsers_JsonCodec.lazyInstance.value
    }
}

export class IndexingUsers_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingUsers, writer: BaboonBinWriter): void {
        if (this !== IndexingUsers_UEBACodec.lazyInstance.value) {
            IndexingUsers_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.users).length);
            for (const item of value.users) {
                IndexingUser_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, Array.from(value.users).length);
            for (const item of value.users) {
                IndexingUser_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingUsers {
        if (this !== IndexingUsers_UEBACodec .lazyInstance.value) {
            return IndexingUsers_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const users = Array.from({ length: BinTools.readCount(reader) }, () => IndexingUser_UEBACodec.instance.decode(ctx, reader));
        return new IndexingUsers(
            users,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexingUsers_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IndexingUsers_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IndexingUsers'
    public baboonTypeIdentifier() {
        return IndexingUsers_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingUsers_UEBACodec())
    public static get instance(): IndexingUsers_UEBACodec {
        return IndexingUsers_UEBACodec.lazyInstance.value
    }
}