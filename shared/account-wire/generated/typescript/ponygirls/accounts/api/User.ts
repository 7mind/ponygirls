import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class User implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _login: string;
    private readonly _displayName: string;
    private readonly _actor: string;

    constructor(id: string, login: string, displayName: string, actor: string) {
        this._id = id
        this._login = login
        this._displayName = displayName
        this._actor = actor
    }

    public get id(): string {
        return this._id;
    }
    public get login(): string {
        return this._login;
    }
    public get displayName(): string {
        return this._displayName;
    }
    public get actor(): string {
        return this._actor;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            login: this._login,
            displayName: this._displayName,
            actor: this._actor
        };
    }

    public with(overrides: {id?: string; login?: string; displayName?: string; actor?: string}): User {
        return new User(
            'id' in overrides ? overrides.id! : this._id,
            'login' in overrides ? overrides.login! : this._login,
            'displayName' in overrides ? overrides.displayName! : this._displayName,
            'actor' in overrides ? overrides.actor! : this._actor
        );
    }

    public static fromPlain(obj: {id: string; login: string; displayName: string; actor: string}): User {
        return new User(
            obj.id,
            obj.login,
            obj.displayName,
            obj.actor
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return User.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return User.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#User'
    public baboonTypeIdentifier() {
        return User.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return User.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return User.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return User.BaboonMinReaderVersions
    }
    public static jsonCodec(): User_JsonCodec {
        return User_JsonCodec.instance
    }
    public static binCodec(): User_UEBACodec {
        return User_UEBACodec.instance
    }
}

export class User_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: User): unknown {
        if (this !== User_JsonCodec.lazyInstance.value) {
          return User_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "login": value.login,
            "displayName": value.displayName,
            "actor": value.actor,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): User {
        if (this !== User_JsonCodec .lazyInstance.value) {
            return User_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new User (
            obj["id"] as string,
            obj["login"] as string,
            obj["displayName"] as string,
            obj["actor"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return User_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return User_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#User'
    public baboonTypeIdentifier() {
        return User_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new User_JsonCodec())
    public static get instance(): User_JsonCodec {
        return User_JsonCodec.lazyInstance.value
    }
}

export class User_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: User, writer: BaboonBinWriter): void {
        if (this !== User_UEBACodec.lazyInstance.value) {
            User_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.login);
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
                BinTools.writeString(buffer, value.displayName);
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
                BinTools.writeString(buffer, value.actor);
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
            BinTools.writeString(writer, value.login);
            BinTools.writeString(writer, value.displayName);
            BinTools.writeString(writer, value.actor);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): User {
        if (this !== User_UEBACodec .lazyInstance.value) {
            return User_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const login = BinTools.readString(reader);
        const displayName = BinTools.readString(reader);
        const actor = BinTools.readString(reader);
        return new User(
            id,
            login,
            displayName,
            actor,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return User_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return User_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#User'
    public baboonTypeIdentifier() {
        return User_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new User_UEBACodec())
    public static get instance(): User_UEBACodec {
        return User_UEBACodec.lazyInstance.value
    }
}