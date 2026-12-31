import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Permissions implements BaboonGeneratedLatest {
    private readonly _email: boolean;
    private readonly _password: boolean;
    private readonly _totp: boolean;
    private readonly _users: boolean;
    private readonly _enrollment: boolean;
    private readonly _reset: boolean;

    constructor(email: boolean, password: boolean, totp: boolean, users: boolean, enrollment: boolean, reset: boolean) {
        this._email = email
        this._password = password
        this._totp = totp
        this._users = users
        this._enrollment = enrollment
        this._reset = reset
    }

    public get email(): boolean {
        return this._email;
    }
    public get password(): boolean {
        return this._password;
    }
    public get totp(): boolean {
        return this._totp;
    }
    public get users(): boolean {
        return this._users;
    }
    public get enrollment(): boolean {
        return this._enrollment;
    }
    public get reset(): boolean {
        return this._reset;
    }

    public toJSON(): Record<string, unknown> {
        return {
            email: this._email,
            password: this._password,
            totp: this._totp,
            users: this._users,
            enrollment: this._enrollment,
            reset: this._reset
        };
    }

    public with(overrides: {email?: boolean; password?: boolean; totp?: boolean; users?: boolean; enrollment?: boolean; reset?: boolean}): Permissions {
        return new Permissions(
            'email' in overrides ? overrides.email! : this._email,
            'password' in overrides ? overrides.password! : this._password,
            'totp' in overrides ? overrides.totp! : this._totp,
            'users' in overrides ? overrides.users! : this._users,
            'enrollment' in overrides ? overrides.enrollment! : this._enrollment,
            'reset' in overrides ? overrides.reset! : this._reset
        );
    }

    public static fromPlain(obj: {email: boolean; password: boolean; totp: boolean; users: boolean; enrollment: boolean; reset: boolean}): Permissions {
        return new Permissions(
            obj.email,
            obj.password,
            obj.totp,
            obj.users,
            obj.enrollment,
            obj.reset
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Permissions.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Permissions.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Permissions'
    public baboonTypeIdentifier() {
        return Permissions.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Permissions.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Permissions.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Permissions.BaboonMinReaderVersions
    }
    public static jsonCodec(): Permissions_JsonCodec {
        return Permissions_JsonCodec.instance
    }
    public static binCodec(): Permissions_UEBACodec {
        return Permissions_UEBACodec.instance
    }
}

export class Permissions_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Permissions): unknown {
        if (this !== Permissions_JsonCodec.lazyInstance.value) {
          return Permissions_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "email": value.email,
            "password": value.password,
            "totp": value.totp,
            "users": value.users,
            "enrollment": value.enrollment,
            "reset": value.reset,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Permissions {
        if (this !== Permissions_JsonCodec .lazyInstance.value) {
            return Permissions_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Permissions (
            obj["email"] as boolean,
            obj["password"] as boolean,
            obj["totp"] as boolean,
            obj["users"] as boolean,
            obj["enrollment"] as boolean,
            obj["reset"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Permissions_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Permissions_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Permissions'
    public baboonTypeIdentifier() {
        return Permissions_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Permissions_JsonCodec())
    public static get instance(): Permissions_JsonCodec {
        return Permissions_JsonCodec.lazyInstance.value
    }
}

export class Permissions_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Permissions, writer: BaboonBinWriter): void {
        if (this !== Permissions_UEBACodec.lazyInstance.value) {
            Permissions_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.email);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.password);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.totp);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.users);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.enrollment);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.reset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeBool(writer, value.email);
            BinTools.writeBool(writer, value.password);
            BinTools.writeBool(writer, value.totp);
            BinTools.writeBool(writer, value.users);
            BinTools.writeBool(writer, value.enrollment);
            BinTools.writeBool(writer, value.reset);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Permissions {
        if (this !== Permissions_UEBACodec .lazyInstance.value) {
            return Permissions_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const email = BinTools.readBool(reader);
        const password = BinTools.readBool(reader);
        const totp = BinTools.readBool(reader);
        const users = BinTools.readBool(reader);
        const enrollment = BinTools.readBool(reader);
        const reset = BinTools.readBool(reader);
        return new Permissions(
            email,
            password,
            totp,
            users,
            enrollment,
            reset,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Permissions_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Permissions_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Permissions'
    public baboonTypeIdentifier() {
        return Permissions_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Permissions_UEBACodec())
    public static get instance(): Permissions_UEBACodec {
        return Permissions_UEBACodec.lazyInstance.value
    }
}