import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {ManagedUser, ManagedUser_JsonCodec, ManagedUser_UEBACodec} from './ManagedUser.js'

export class ManagedUsers implements BaboonGeneratedLatest {
    private readonly _users: Array<ManagedUser>;

    constructor(users: Array<ManagedUser>) {
        this._users = users
    }

    public get users(): Array<ManagedUser> {
        return this._users;
    }

    public toJSON(): Record<string, unknown> {
        return {
            users: this._users
        };
    }

    public with(overrides: {users?: Array<ManagedUser>}): ManagedUsers {
        return new ManagedUsers(
            'users' in overrides ? overrides.users! : this._users
        );
    }

    public static fromPlain(obj: {users: Array<ManagedUser>}): ManagedUsers {
        return new ManagedUsers(
            obj.users
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManagedUsers.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ManagedUsers.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ManagedUsers'
    public baboonTypeIdentifier() {
        return ManagedUsers.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ManagedUsers.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ManagedUsers.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ManagedUsers.BaboonMinReaderVersions
    }
    public static jsonCodec(): ManagedUsers_JsonCodec {
        return ManagedUsers_JsonCodec.instance
    }
    public static binCodec(): ManagedUsers_UEBACodec {
        return ManagedUsers_UEBACodec.instance
    }
}

export class ManagedUsers_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ManagedUsers): unknown {
        if (this !== ManagedUsers_JsonCodec.lazyInstance.value) {
          return ManagedUsers_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "users": Array.from(value.users).map(item => ManagedUser_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ManagedUsers {
        if (this !== ManagedUsers_JsonCodec .lazyInstance.value) {
            return ManagedUsers_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ManagedUsers (
            (obj["users"] as unknown[]).map(item => ManagedUser_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManagedUsers_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ManagedUsers_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ManagedUsers'
    public baboonTypeIdentifier() {
        return ManagedUsers_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManagedUsers_JsonCodec())
    public static get instance(): ManagedUsers_JsonCodec {
        return ManagedUsers_JsonCodec.lazyInstance.value
    }
}

export class ManagedUsers_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ManagedUsers, writer: BaboonBinWriter): void {
        if (this !== ManagedUsers_UEBACodec.lazyInstance.value) {
            ManagedUsers_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                ManagedUser_UEBACodec.instance.encode(ctx, item, buffer);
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
                ManagedUser_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ManagedUsers {
        if (this !== ManagedUsers_UEBACodec .lazyInstance.value) {
            return ManagedUsers_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const users = Array.from({ length: BinTools.readCount(reader) }, () => ManagedUser_UEBACodec.instance.decode(ctx, reader));
        return new ManagedUsers(
            users,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManagedUsers_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ManagedUsers_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ManagedUsers'
    public baboonTypeIdentifier() {
        return ManagedUsers_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManagedUsers_UEBACodec())
    public static get instance(): ManagedUsers_UEBACodec {
        return ManagedUsers_UEBACodec.lazyInstance.value
    }
}