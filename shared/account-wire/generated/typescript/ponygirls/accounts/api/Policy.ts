import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {PasswordPolicy, PasswordPolicy_JsonCodec, PasswordPolicy_UEBACodec} from './PasswordPolicy.js'
import {Provider, Provider_JsonCodec, Provider_UEBACodec} from './Provider.js'
import {TotpPolicy, TotpPolicy_JsonCodec, TotpPolicy_UEBACodec} from './TotpPolicy.js'
import {UsernamePolicy, UsernamePolicy_JsonCodec, UsernamePolicy_UEBACodec} from './UsernamePolicy.js'

export class Policy implements BaboonGeneratedLatest {
    private readonly _signup: boolean;
    private readonly _approval: boolean;
    private readonly _enrollment: boolean;
    private readonly _reset: boolean;
    private readonly _issuer: string;
    private readonly _username: UsernamePolicy;
    private readonly _password: PasswordPolicy;
    private readonly _totp: TotpPolicy;
    private readonly _providers: Array<Provider> | undefined;
    private readonly _passwordForm: string | undefined;

    constructor(signup: boolean, approval: boolean, enrollment: boolean, reset: boolean, issuer: string, username: UsernamePolicy, password: PasswordPolicy, totp: TotpPolicy, providers: Array<Provider> | undefined, passwordForm: string | undefined) {
        this._signup = signup
        this._approval = approval
        this._enrollment = enrollment
        this._reset = reset
        this._issuer = issuer
        this._username = username
        this._password = password
        this._totp = totp
        this._providers = providers
        this._passwordForm = passwordForm
    }

    public get signup(): boolean {
        return this._signup;
    }
    public get approval(): boolean {
        return this._approval;
    }
    public get enrollment(): boolean {
        return this._enrollment;
    }
    public get reset(): boolean {
        return this._reset;
    }
    public get issuer(): string {
        return this._issuer;
    }
    public get username(): UsernamePolicy {
        return this._username;
    }
    public get password(): PasswordPolicy {
        return this._password;
    }
    public get totp(): TotpPolicy {
        return this._totp;
    }
    public get providers(): Array<Provider> | undefined {
        return this._providers;
    }
    public get passwordForm(): string | undefined {
        return this._passwordForm;
    }

    public toJSON(): Record<string, unknown> {
        return {
            signup: this._signup,
            approval: this._approval,
            enrollment: this._enrollment,
            reset: this._reset,
            issuer: this._issuer,
            username: this._username,
            password: this._password,
            totp: this._totp,
            providers: this._providers !== undefined ? this._providers : undefined,
            passwordForm: this._passwordForm !== undefined ? this._passwordForm : undefined
        };
    }

    public with(overrides: {signup?: boolean; approval?: boolean; enrollment?: boolean; reset?: boolean; issuer?: string; username?: UsernamePolicy; password?: PasswordPolicy; totp?: TotpPolicy; providers?: Array<Provider> | undefined; passwordForm?: string | undefined}): Policy {
        return new Policy(
            'signup' in overrides ? overrides.signup! : this._signup,
            'approval' in overrides ? overrides.approval! : this._approval,
            'enrollment' in overrides ? overrides.enrollment! : this._enrollment,
            'reset' in overrides ? overrides.reset! : this._reset,
            'issuer' in overrides ? overrides.issuer! : this._issuer,
            'username' in overrides ? overrides.username! : this._username,
            'password' in overrides ? overrides.password! : this._password,
            'totp' in overrides ? overrides.totp! : this._totp,
            'providers' in overrides ? overrides.providers! : this._providers,
            'passwordForm' in overrides ? overrides.passwordForm! : this._passwordForm
        );
    }

    public static fromPlain(obj: {signup: boolean; approval: boolean; enrollment: boolean; reset: boolean; issuer: string; username: UsernamePolicy; password: PasswordPolicy; totp: TotpPolicy; providers: Array<Provider> | undefined; passwordForm: string | undefined}): Policy {
        return new Policy(
            obj.signup,
            obj.approval,
            obj.enrollment,
            obj.reset,
            obj.issuer,
            obj.username,
            obj.password,
            obj.totp,
            obj.providers,
            obj.passwordForm
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Policy.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Policy.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Policy'
    public baboonTypeIdentifier() {
        return Policy.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Policy.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Policy.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Policy.BaboonMinReaderVersions
    }
    public static jsonCodec(): Policy_JsonCodec {
        return Policy_JsonCodec.instance
    }
    public static binCodec(): Policy_UEBACodec {
        return Policy_UEBACodec.instance
    }
}

export class Policy_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Policy): unknown {
        if (this !== Policy_JsonCodec.lazyInstance.value) {
          return Policy_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "signup": value.signup,
            "approval": value.approval,
            "enrollment": value.enrollment,
            "reset": value.reset,
            "issuer": value.issuer,
            "username": UsernamePolicy_JsonCodec.instance.encode(BaboonCodecContext.Default, value.username),
            "password": PasswordPolicy_JsonCodec.instance.encode(BaboonCodecContext.Default, value.password),
            "totp": TotpPolicy_JsonCodec.instance.encode(BaboonCodecContext.Default, value.totp),
            "providers": value.providers === undefined ? null : Array.from(value.providers).map(item => Provider_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "passwordForm": value.passwordForm === undefined ? null : value.passwordForm,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Policy {
        if (this !== Policy_JsonCodec .lazyInstance.value) {
            return Policy_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Policy (
            obj["signup"] as boolean,
            obj["approval"] as boolean,
            obj["enrollment"] as boolean,
            obj["reset"] as boolean,
            obj["issuer"] as string,
            UsernamePolicy_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["username"]),
            PasswordPolicy_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["password"]),
            TotpPolicy_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["totp"]),
            obj["providers"] === undefined || obj["providers"] === null ? undefined : obj["providers"] === undefined || obj["providers"] === null ? undefined : (obj["providers"] as unknown[]).map(item => Provider_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["passwordForm"] === undefined || obj["passwordForm"] === null ? undefined : obj["passwordForm"] === undefined || obj["passwordForm"] === null ? undefined : obj["passwordForm"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Policy_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Policy_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Policy'
    public baboonTypeIdentifier() {
        return Policy_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Policy_JsonCodec())
    public static get instance(): Policy_JsonCodec {
        return Policy_JsonCodec.lazyInstance.value
    }
}

export class Policy_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Policy, writer: BaboonBinWriter): void {
        if (this !== Policy_UEBACodec.lazyInstance.value) {
            Policy_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.signup);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.approval);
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
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.issuer);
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
                UsernamePolicy_UEBACodec.instance.encode(ctx, value.username, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                PasswordPolicy_UEBACodec.instance.encode(ctx, value.password, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 9)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                TotpPolicy_UEBACodec.instance.encode(ctx, value.totp, buffer);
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
                if (value.providers === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, Array.from(value.providers).length);
                for (const item of value.providers) {
                    Provider_UEBACodec.instance.encode(ctx, item, buffer);
                }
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
                if (value.passwordForm === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.passwordForm);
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
            BinTools.writeBool(writer, value.signup);
            BinTools.writeBool(writer, value.approval);
            BinTools.writeBool(writer, value.enrollment);
            BinTools.writeBool(writer, value.reset);
            BinTools.writeString(writer, value.issuer);
            UsernamePolicy_UEBACodec.instance.encode(ctx, value.username, writer);
            PasswordPolicy_UEBACodec.instance.encode(ctx, value.password, writer);
            TotpPolicy_UEBACodec.instance.encode(ctx, value.totp, writer);
            if (value.providers === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, Array.from(value.providers).length);
                for (const item of value.providers) {
                    Provider_UEBACodec.instance.encode(ctx, item, writer);
                }
            }
            if (value.passwordForm === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.passwordForm);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Policy {
        if (this !== Policy_UEBACodec .lazyInstance.value) {
            return Policy_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const signup = BinTools.readBool(reader);
        const approval = BinTools.readBool(reader);
        const enrollment = BinTools.readBool(reader);
        const reset = BinTools.readBool(reader);
        const issuer = BinTools.readString(reader);
        const username = UsernamePolicy_UEBACodec.instance.decode(ctx, reader);
        const password = PasswordPolicy_UEBACodec.instance.decode(ctx, reader);
        const totp = TotpPolicy_UEBACodec.instance.decode(ctx, reader);
        const providers = (!BinTools.readBool(reader) ? undefined : Array.from({ length: BinTools.readCount(reader) }, () => Provider_UEBACodec.instance.decode(ctx, reader)));
        const passwordForm = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new Policy(
            signup,
            approval,
            enrollment,
            reset,
            issuer,
            username,
            password,
            totp,
            providers,
            passwordForm,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Policy_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Policy_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Policy'
    public baboonTypeIdentifier() {
        return Policy_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Policy_UEBACodec())
    public static get instance(): Policy_UEBACodec {
        return Policy_UEBACodec.lazyInstance.value
    }
}