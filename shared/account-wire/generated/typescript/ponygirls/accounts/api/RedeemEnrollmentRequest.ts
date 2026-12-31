import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class RedeemEnrollmentRequest implements BaboonGeneratedLatest {
    private readonly _code: string;
    private readonly _email: string | undefined;
    private readonly _password: string;
    private readonly _totpSecret: string;
    private readonly _totpCode: string;
    private readonly _requireTotp: boolean;

    constructor(code: string, email: string | undefined, password: string, totpSecret: string, totpCode: string, requireTotp: boolean) {
        this._code = code
        this._email = email
        this._password = password
        this._totpSecret = totpSecret
        this._totpCode = totpCode
        this._requireTotp = requireTotp
    }

    public get code(): string {
        return this._code;
    }
    public get email(): string | undefined {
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
            code: this._code,
            email: this._email !== undefined ? this._email : undefined,
            password: this._password,
            totpSecret: this._totpSecret,
            totpCode: this._totpCode,
            requireTotp: this._requireTotp
        };
    }

    public with(overrides: {code?: string; email?: string | undefined; password?: string; totpSecret?: string; totpCode?: string; requireTotp?: boolean}): RedeemEnrollmentRequest {
        return new RedeemEnrollmentRequest(
            'code' in overrides ? overrides.code! : this._code,
            'email' in overrides ? overrides.email! : this._email,
            'password' in overrides ? overrides.password! : this._password,
            'totpSecret' in overrides ? overrides.totpSecret! : this._totpSecret,
            'totpCode' in overrides ? overrides.totpCode! : this._totpCode,
            'requireTotp' in overrides ? overrides.requireTotp! : this._requireTotp
        );
    }

    public static fromPlain(obj: {code: string; email: string | undefined; password: string; totpSecret: string; totpCode: string; requireTotp: boolean}): RedeemEnrollmentRequest {
        return new RedeemEnrollmentRequest(
            obj.code,
            obj.email,
            obj.password,
            obj.totpSecret,
            obj.totpCode,
            obj.requireTotp
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RedeemEnrollmentRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return RedeemEnrollmentRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#RedeemEnrollmentRequest'
    public baboonTypeIdentifier() {
        return RedeemEnrollmentRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return RedeemEnrollmentRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return RedeemEnrollmentRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return RedeemEnrollmentRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): RedeemEnrollmentRequest_JsonCodec {
        return RedeemEnrollmentRequest_JsonCodec.instance
    }
    public static binCodec(): RedeemEnrollmentRequest_UEBACodec {
        return RedeemEnrollmentRequest_UEBACodec.instance
    }
}

export class RedeemEnrollmentRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RedeemEnrollmentRequest): unknown {
        if (this !== RedeemEnrollmentRequest_JsonCodec.lazyInstance.value) {
          return RedeemEnrollmentRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "code": value.code,
            "email": value.email === undefined ? null : value.email,
            "password": value.password,
            "totpSecret": value.totpSecret,
            "totpCode": value.totpCode,
            "requireTotp": value.requireTotp,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RedeemEnrollmentRequest {
        if (this !== RedeemEnrollmentRequest_JsonCodec .lazyInstance.value) {
            return RedeemEnrollmentRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RedeemEnrollmentRequest (
            obj["code"] as string,
            obj["email"] === undefined || obj["email"] === null ? undefined : obj["email"] === undefined || obj["email"] === null ? undefined : obj["email"] as string,
            obj["password"] as string,
            obj["totpSecret"] as string,
            obj["totpCode"] as string,
            obj["requireTotp"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RedeemEnrollmentRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return RedeemEnrollmentRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#RedeemEnrollmentRequest'
    public baboonTypeIdentifier() {
        return RedeemEnrollmentRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RedeemEnrollmentRequest_JsonCodec())
    public static get instance(): RedeemEnrollmentRequest_JsonCodec {
        return RedeemEnrollmentRequest_JsonCodec.lazyInstance.value
    }
}

export class RedeemEnrollmentRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RedeemEnrollmentRequest, writer: BaboonBinWriter): void {
        if (this !== RedeemEnrollmentRequest_UEBACodec.lazyInstance.value) {
            RedeemEnrollmentRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.code);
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
                if (value.email === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.email);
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
            BinTools.writeString(writer, value.code);
            if (value.email === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.email);
            }
            BinTools.writeString(writer, value.password);
            BinTools.writeString(writer, value.totpSecret);
            BinTools.writeString(writer, value.totpCode);
            BinTools.writeBool(writer, value.requireTotp);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RedeemEnrollmentRequest {
        if (this !== RedeemEnrollmentRequest_UEBACodec .lazyInstance.value) {
            return RedeemEnrollmentRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const code = BinTools.readString(reader);
        const email = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const password = BinTools.readString(reader);
        const totpSecret = BinTools.readString(reader);
        const totpCode = BinTools.readString(reader);
        const requireTotp = BinTools.readBool(reader);
        return new RedeemEnrollmentRequest(
            code,
            email,
            password,
            totpSecret,
            totpCode,
            requireTotp,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RedeemEnrollmentRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return RedeemEnrollmentRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#RedeemEnrollmentRequest'
    public baboonTypeIdentifier() {
        return RedeemEnrollmentRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RedeemEnrollmentRequest_UEBACodec())
    public static get instance(): RedeemEnrollmentRequest_UEBACodec {
        return RedeemEnrollmentRequest_UEBACodec.lazyInstance.value
    }
}