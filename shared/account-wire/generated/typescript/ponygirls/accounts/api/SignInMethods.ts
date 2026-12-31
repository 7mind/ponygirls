import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {AdmissionRule, AdmissionRule_JsonCodec, AdmissionRule_UEBACodec} from './AdmissionRule.js'
import {SignInProvider, SignInProvider_JsonCodec, SignInProvider_UEBACodec} from './SignInProvider.js'
import {Switches, Switches_JsonCodec, Switches_UEBACodec} from './Switches.js'

export class SignInMethods implements BaboonGeneratedLatest {
    private readonly _origin: string | undefined;
    private readonly _sessionDays: number | undefined;
    private readonly _otherwise: string | undefined;
    private readonly _passwordForm: string | undefined;
    private readonly _providers: Array<SignInProvider>;
    private readonly _rules: Array<AdmissionRule>;
    private readonly _switches: Switches;

    constructor(origin: string | undefined, sessionDays: number | undefined, otherwise: string | undefined, passwordForm: string | undefined, providers: Array<SignInProvider>, rules: Array<AdmissionRule>, switches: Switches) {
        this._origin = origin
        this._sessionDays = sessionDays
        this._otherwise = otherwise
        this._passwordForm = passwordForm
        this._providers = providers
        this._rules = rules
        this._switches = switches
    }

    public get origin(): string | undefined {
        return this._origin;
    }
    public get sessionDays(): number | undefined {
        return this._sessionDays;
    }
    public get otherwise(): string | undefined {
        return this._otherwise;
    }
    public get passwordForm(): string | undefined {
        return this._passwordForm;
    }
    public get providers(): Array<SignInProvider> {
        return this._providers;
    }
    public get rules(): Array<AdmissionRule> {
        return this._rules;
    }
    public get switches(): Switches {
        return this._switches;
    }

    public toJSON(): Record<string, unknown> {
        return {
            origin: this._origin !== undefined ? this._origin : undefined,
            sessionDays: this._sessionDays !== undefined ? this._sessionDays : undefined,
            otherwise: this._otherwise !== undefined ? this._otherwise : undefined,
            passwordForm: this._passwordForm !== undefined ? this._passwordForm : undefined,
            providers: this._providers,
            rules: this._rules,
            switches: this._switches
        };
    }

    public with(overrides: {origin?: string | undefined; sessionDays?: number | undefined; otherwise?: string | undefined; passwordForm?: string | undefined; providers?: Array<SignInProvider>; rules?: Array<AdmissionRule>; switches?: Switches}): SignInMethods {
        return new SignInMethods(
            'origin' in overrides ? overrides.origin! : this._origin,
            'sessionDays' in overrides ? overrides.sessionDays! : this._sessionDays,
            'otherwise' in overrides ? overrides.otherwise! : this._otherwise,
            'passwordForm' in overrides ? overrides.passwordForm! : this._passwordForm,
            'providers' in overrides ? overrides.providers! : this._providers,
            'rules' in overrides ? overrides.rules! : this._rules,
            'switches' in overrides ? overrides.switches! : this._switches
        );
    }

    public static fromPlain(obj: {origin: string | undefined; sessionDays: number | undefined; otherwise: string | undefined; passwordForm: string | undefined; providers: Array<SignInProvider>; rules: Array<AdmissionRule>; switches: Switches}): SignInMethods {
        return new SignInMethods(
            obj.origin,
            obj.sessionDays,
            obj.otherwise,
            obj.passwordForm,
            obj.providers,
            obj.rules,
            obj.switches
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignInMethods.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignInMethods.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignInMethods'
    public baboonTypeIdentifier() {
        return SignInMethods.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SignInMethods.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SignInMethods.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SignInMethods.BaboonMinReaderVersions
    }
    public static jsonCodec(): SignInMethods_JsonCodec {
        return SignInMethods_JsonCodec.instance
    }
    public static binCodec(): SignInMethods_UEBACodec {
        return SignInMethods_UEBACodec.instance
    }
}

export class SignInMethods_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SignInMethods): unknown {
        if (this !== SignInMethods_JsonCodec.lazyInstance.value) {
          return SignInMethods_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "origin": value.origin === undefined ? null : value.origin,
            "sessionDays": value.sessionDays === undefined ? null : value.sessionDays,
            "otherwise": value.otherwise === undefined ? null : value.otherwise,
            "passwordForm": value.passwordForm === undefined ? null : value.passwordForm,
            "providers": Array.from(value.providers).map(item => SignInProvider_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "rules": Array.from(value.rules).map(item => AdmissionRule_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "switches": Switches_JsonCodec.instance.encode(BaboonCodecContext.Default, value.switches),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SignInMethods {
        if (this !== SignInMethods_JsonCodec .lazyInstance.value) {
            return SignInMethods_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SignInMethods (
            obj["origin"] === undefined || obj["origin"] === null ? undefined : obj["origin"] === undefined || obj["origin"] === null ? undefined : obj["origin"] as string,
            obj["sessionDays"] === undefined || obj["sessionDays"] === null ? undefined : obj["sessionDays"] === undefined || obj["sessionDays"] === null ? undefined : BaboonJsonDecode.i32(obj["sessionDays"]),
            obj["otherwise"] === undefined || obj["otherwise"] === null ? undefined : obj["otherwise"] === undefined || obj["otherwise"] === null ? undefined : obj["otherwise"] as string,
            obj["passwordForm"] === undefined || obj["passwordForm"] === null ? undefined : obj["passwordForm"] === undefined || obj["passwordForm"] === null ? undefined : obj["passwordForm"] as string,
            (obj["providers"] as unknown[]).map(item => SignInProvider_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["rules"] as unknown[]).map(item => AdmissionRule_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            Switches_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["switches"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignInMethods_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignInMethods_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignInMethods'
    public baboonTypeIdentifier() {
        return SignInMethods_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignInMethods_JsonCodec())
    public static get instance(): SignInMethods_JsonCodec {
        return SignInMethods_JsonCodec.lazyInstance.value
    }
}

export class SignInMethods_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SignInMethods, writer: BaboonBinWriter): void {
        if (this !== SignInMethods_UEBACodec.lazyInstance.value) {
            SignInMethods_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.origin === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.origin);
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
                if (value.sessionDays === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.sessionDays);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.otherwise === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.otherwise);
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
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.providers).length);
            for (const item of value.providers) {
                SignInProvider_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.rules).length);
            for (const item of value.rules) {
                AdmissionRule_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Switches_UEBACodec.instance.encode(ctx, value.switches, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 5)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            if (value.origin === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.origin);
            }
            if (value.sessionDays === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.sessionDays);
            }
            if (value.otherwise === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.otherwise);
            }
            if (value.passwordForm === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.passwordForm);
            }
            BinTools.writeI32(writer, Array.from(value.providers).length);
            for (const item of value.providers) {
                SignInProvider_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.rules).length);
            for (const item of value.rules) {
                AdmissionRule_UEBACodec.instance.encode(ctx, item, writer);
            }
            Switches_UEBACodec.instance.encode(ctx, value.switches, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SignInMethods {
        if (this !== SignInMethods_UEBACodec .lazyInstance.value) {
            return SignInMethods_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const origin = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const sessionDays = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const otherwise = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const passwordForm = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const providers = Array.from({ length: BinTools.readCount(reader) }, () => SignInProvider_UEBACodec.instance.decode(ctx, reader));
        const rules = Array.from({ length: BinTools.readCount(reader) }, () => AdmissionRule_UEBACodec.instance.decode(ctx, reader));
        const switches = Switches_UEBACodec.instance.decode(ctx, reader);
        return new SignInMethods(
            origin,
            sessionDays,
            otherwise,
            passwordForm,
            providers,
            rules,
            switches,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignInMethods_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignInMethods_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignInMethods'
    public baboonTypeIdentifier() {
        return SignInMethods_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignInMethods_UEBACodec())
    public static get instance(): SignInMethods_UEBACodec {
        return SignInMethods_UEBACodec.lazyInstance.value
    }
}