import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {PublicSetting, PublicSetting_JsonCodec, PublicSetting_UEBACodec} from './PublicSetting.js'

export class SignInProvider implements BaboonGeneratedLatest {
    private readonly _name: string;
    private readonly _kind: string;
    private readonly _enabled: boolean;
    private readonly _label: string;
    private readonly _redirect: string;
    private readonly _settings: Array<PublicSetting>;
    private readonly _keysFetchedAt: string | undefined;

    constructor(name: string, kind: string, enabled: boolean, label: string, redirect: string, settings: Array<PublicSetting>, keysFetchedAt: string | undefined) {
        this._name = name
        this._kind = kind
        this._enabled = enabled
        this._label = label
        this._redirect = redirect
        this._settings = settings
        this._keysFetchedAt = keysFetchedAt
    }

    public get name(): string {
        return this._name;
    }
    public get kind(): string {
        return this._kind;
    }
    public get enabled(): boolean {
        return this._enabled;
    }
    public get label(): string {
        return this._label;
    }
    public get redirect(): string {
        return this._redirect;
    }
    public get settings(): Array<PublicSetting> {
        return this._settings;
    }
    public get keysFetchedAt(): string | undefined {
        return this._keysFetchedAt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            name: this._name,
            kind: this._kind,
            enabled: this._enabled,
            label: this._label,
            redirect: this._redirect,
            settings: this._settings,
            keysFetchedAt: this._keysFetchedAt !== undefined ? this._keysFetchedAt : undefined
        };
    }

    public with(overrides: {name?: string; kind?: string; enabled?: boolean; label?: string; redirect?: string; settings?: Array<PublicSetting>; keysFetchedAt?: string | undefined}): SignInProvider {
        return new SignInProvider(
            'name' in overrides ? overrides.name! : this._name,
            'kind' in overrides ? overrides.kind! : this._kind,
            'enabled' in overrides ? overrides.enabled! : this._enabled,
            'label' in overrides ? overrides.label! : this._label,
            'redirect' in overrides ? overrides.redirect! : this._redirect,
            'settings' in overrides ? overrides.settings! : this._settings,
            'keysFetchedAt' in overrides ? overrides.keysFetchedAt! : this._keysFetchedAt
        );
    }

    public static fromPlain(obj: {name: string; kind: string; enabled: boolean; label: string; redirect: string; settings: Array<PublicSetting>; keysFetchedAt: string | undefined}): SignInProvider {
        return new SignInProvider(
            obj.name,
            obj.kind,
            obj.enabled,
            obj.label,
            obj.redirect,
            obj.settings,
            obj.keysFetchedAt
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignInProvider.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignInProvider.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignInProvider'
    public baboonTypeIdentifier() {
        return SignInProvider.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SignInProvider.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SignInProvider.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SignInProvider.BaboonMinReaderVersions
    }
    public static jsonCodec(): SignInProvider_JsonCodec {
        return SignInProvider_JsonCodec.instance
    }
    public static binCodec(): SignInProvider_UEBACodec {
        return SignInProvider_UEBACodec.instance
    }
}

export class SignInProvider_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SignInProvider): unknown {
        if (this !== SignInProvider_JsonCodec.lazyInstance.value) {
          return SignInProvider_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "name": value.name,
            "kind": value.kind,
            "enabled": value.enabled,
            "label": value.label,
            "redirect": value.redirect,
            "settings": Array.from(value.settings).map(item => PublicSetting_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "keysFetchedAt": value.keysFetchedAt === undefined ? null : value.keysFetchedAt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SignInProvider {
        if (this !== SignInProvider_JsonCodec .lazyInstance.value) {
            return SignInProvider_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SignInProvider (
            obj["name"] as string,
            obj["kind"] as string,
            obj["enabled"] as boolean,
            obj["label"] as string,
            obj["redirect"] as string,
            (obj["settings"] as unknown[]).map(item => PublicSetting_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["keysFetchedAt"] === undefined || obj["keysFetchedAt"] === null ? undefined : obj["keysFetchedAt"] === undefined || obj["keysFetchedAt"] === null ? undefined : obj["keysFetchedAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignInProvider_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignInProvider_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignInProvider'
    public baboonTypeIdentifier() {
        return SignInProvider_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignInProvider_JsonCodec())
    public static get instance(): SignInProvider_JsonCodec {
        return SignInProvider_JsonCodec.lazyInstance.value
    }
}

export class SignInProvider_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SignInProvider, writer: BaboonBinWriter): void {
        if (this !== SignInProvider_UEBACodec.lazyInstance.value) {
            SignInProvider_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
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
                BinTools.writeString(buffer, value.kind);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.enabled);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.label);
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
                BinTools.writeString(buffer, value.redirect);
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
                BinTools.writeI32(buffer, Array.from(value.settings).length);
            for (const item of value.settings) {
                PublicSetting_UEBACodec.instance.encode(ctx, item, buffer);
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
                if (value.keysFetchedAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.keysFetchedAt);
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
            BinTools.writeString(writer, value.name);
            BinTools.writeString(writer, value.kind);
            BinTools.writeBool(writer, value.enabled);
            BinTools.writeString(writer, value.label);
            BinTools.writeString(writer, value.redirect);
            BinTools.writeI32(writer, Array.from(value.settings).length);
            for (const item of value.settings) {
                PublicSetting_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.keysFetchedAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.keysFetchedAt);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SignInProvider {
        if (this !== SignInProvider_UEBACodec .lazyInstance.value) {
            return SignInProvider_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        const kind = BinTools.readString(reader);
        const enabled = BinTools.readBool(reader);
        const label = BinTools.readString(reader);
        const redirect = BinTools.readString(reader);
        const settings = Array.from({ length: BinTools.readCount(reader) }, () => PublicSetting_UEBACodec.instance.decode(ctx, reader));
        const keysFetchedAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new SignInProvider(
            name,
            kind,
            enabled,
            label,
            redirect,
            settings,
            keysFetchedAt,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignInProvider_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignInProvider_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignInProvider'
    public baboonTypeIdentifier() {
        return SignInProvider_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignInProvider_UEBACodec())
    public static get instance(): SignInProvider_UEBACodec {
        return SignInProvider_UEBACodec.lazyInstance.value
    }
}