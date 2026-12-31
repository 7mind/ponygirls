import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class SignupRequest implements BaboonGeneratedLatest {
    private readonly _username: string;
    private readonly _email: string;
    private readonly _password: string;
    private readonly _totpSecret: string;
    private readonly _totpCode: string;
    private readonly _requireTotp: boolean;

    constructor(username: string, email: string, password: string, totpSecret: string, totpCode: string, requireTotp: boolean) {
        this._username = username
        this._email = email
        this._password = password
        this._totpSecret = totpSecret
        this._totpCode = totpCode
        this._requireTotp = requireTotp
    }

    public get username(): string {
        return this._username;
    }
    public get email(): string {
        return this._email;
    }
    public get password(): string {
        return this._password;
    }
    public get totpSecret(): string {
        return this._totpSecret;
    }
    public get totpCode(): string {
        return this._totpCode;
    }
    public get requireTotp(): boolean {
        return this._requireTotp;
    }

    public toJSON(): Record<string, unknown> {
        return {
            username: this._username,
            email: this._email,
            password: this._password,
            totpSecret: this._totpSecret,
            totpCode: this._totpCode,
            requireTotp: this._requireTotp
        };
    }

    public with(overrides: {username?: string; email?: string; password?: string; totpSecret?: string; totpCode?: string; requireTotp?: boolean}): SignupRequest {
        return new SignupRequest(
            'username' in overrides ? overrides.username! : this._username,
            'email' in overrides ? overrides.email! : this._email,
            'password' in overrides ? overrides.password! : this._password,
            'totpSecret' in overrides ? overrides.totpSecret! : this._totpSecret,
            'totpCode' in overrides ? overrides.totpCode! : this._totpCode,
            'requireTotp' in overrides ? overrides.requireTotp! : this._requireTotp
        );
    }

    public static fromPlain(obj: {username: string; email: string; password: string; totpSecret: string; totpCode: string; requireTotp: boolean}): SignupRequest {
        return new SignupRequest(
            obj.username,
            obj.email,
            obj.password,
            obj.totpSecret,
            obj.totpCode,
            obj.requireTotp
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignupRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignupRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignupRequest'
    public baboonTypeIdentifier() {
        return SignupRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SignupRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SignupRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SignupRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SignupRequest_JsonCodec {
        return SignupRequest_JsonCodec.instance
    }
    public static binCodec(): SignupRequest_UEBACodec {
        return SignupRequest_UEBACodec.instance
    }
}

export class SignupRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SignupRequest): unknown {
        if (this !== SignupRequest_JsonCodec.lazyInstance.value) {
          return SignupRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "username": value.username,
            "email": value.email,
            "password": value.password,
            "totpSecret": value.totpSecret,
            "totpCode": value.totpCode,
            "requireTotp": value.requireTotp,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SignupRequest {
        if (this !== SignupRequest_JsonCodec .lazyInstance.value) {
            return SignupRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SignupRequest (
            obj["username"] as string,
            obj["email"] as string,
            obj["password"] as string,
            obj["totpSecret"] as string,
            obj["totpCode"] as string,
            obj["requireTotp"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignupRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignupRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignupRequest'
    public baboonTypeIdentifier() {
        return SignupRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignupRequest_JsonCodec())
    public static get instance(): SignupRequest_JsonCodec {
        return SignupRequest_JsonCodec.lazyInstance.value
    }
}

export class SignupRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SignupRequest, writer: BaboonBinWriter): void {
        if (this !== SignupRequest_UEBACodec.lazyInstance.value) {
            SignupRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.username);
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
                BinTools.writeString(buffer, value.email);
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
                BinTools.writeString(buffer, value.password);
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
                BinTools.writeString(buffer, value.totpSecret);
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
                BinTools.writeString(buffer, value.totpCode);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.requireTotp);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.username);
            BinTools.writeString(writer, value.email);
            BinTools.writeString(writer, value.password);
            BinTools.writeString(writer, value.totpSecret);
            BinTools.writeString(writer, value.totpCode);
            BinTools.writeBool(writer, value.requireTotp);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SignupRequest {
        if (this !== SignupRequest_UEBACodec .lazyInstance.value) {
            return SignupRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const username = BinTools.readString(reader);
        const email = BinTools.readString(reader);
        const password = BinTools.readString(reader);
        const totpSecret = BinTools.readString(reader);
        const totpCode = BinTools.readString(reader);
        const requireTotp = BinTools.readBool(reader);
        return new SignupRequest(
            username,
            email,
            password,
            totpSecret,
            totpCode,
            requireTotp,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignupRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignupRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignupRequest'
    public baboonTypeIdentifier() {
        return SignupRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignupRequest_UEBACodec())
    public static get instance(): SignupRequest_UEBACodec {
        return SignupRequest_UEBACodec.lazyInstance.value
    }
}