import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class OwnIdentity implements BaboonGeneratedLatest {
    private readonly _provider: string;
    private readonly _label: string;
    private readonly _login: string | undefined;
    private readonly _name: string | undefined;
    private readonly _checkedAt: string | undefined;

    constructor(provider: string, label: string, login: string | undefined, name: string | undefined, checkedAt: string | undefined) {
        this._provider = provider
        this._label = label
        this._login = login
        this._name = name
        this._checkedAt = checkedAt
    }

    public get provider(): string {
        return this._provider;
    }
    public get label(): string {
        return this._label;
    }
    public get login(): string | undefined {
        return this._login;
    }
    public get name(): string | undefined {
        return this._name;
    }
    public get checkedAt(): string | undefined {
        return this._checkedAt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            provider: this._provider,
            label: this._label,
            login: this._login !== undefined ? this._login : undefined,
            name: this._name !== undefined ? this._name : undefined,
            checkedAt: this._checkedAt !== undefined ? this._checkedAt : undefined
        };
    }

    public with(overrides: {provider?: string; label?: string; login?: string | undefined; name?: string | undefined; checkedAt?: string | undefined}): OwnIdentity {
        return new OwnIdentity(
            'provider' in overrides ? overrides.provider! : this._provider,
            'label' in overrides ? overrides.label! : this._label,
            'login' in overrides ? overrides.login! : this._login,
            'name' in overrides ? overrides.name! : this._name,
            'checkedAt' in overrides ? overrides.checkedAt! : this._checkedAt
        );
    }

    public static fromPlain(obj: {provider: string; label: string; login: string | undefined; name: string | undefined; checkedAt: string | undefined}): OwnIdentity {
        return new OwnIdentity(
            obj.provider,
            obj.label,
            obj.login,
            obj.name,
            obj.checkedAt
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return OwnIdentity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return OwnIdentity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#OwnIdentity'
    public baboonTypeIdentifier() {
        return OwnIdentity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return OwnIdentity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return OwnIdentity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return OwnIdentity.BaboonMinReaderVersions
    }
    public static jsonCodec(): OwnIdentity_JsonCodec {
        return OwnIdentity_JsonCodec.instance
    }
    public static binCodec(): OwnIdentity_UEBACodec {
        return OwnIdentity_UEBACodec.instance
    }
}

export class OwnIdentity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: OwnIdentity): unknown {
        if (this !== OwnIdentity_JsonCodec.lazyInstance.value) {
          return OwnIdentity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "provider": value.provider,
            "label": value.label,
            "login": value.login === undefined ? null : value.login,
            "name": value.name === undefined ? null : value.name,
            "checkedAt": value.checkedAt === undefined ? null : value.checkedAt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): OwnIdentity {
        if (this !== OwnIdentity_JsonCodec .lazyInstance.value) {
            return OwnIdentity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new OwnIdentity (
            obj["provider"] as string,
            obj["label"] as string,
            obj["login"] === undefined || obj["login"] === null ? undefined : obj["login"] === undefined || obj["login"] === null ? undefined : obj["login"] as string,
            obj["name"] === undefined || obj["name"] === null ? undefined : obj["name"] === undefined || obj["name"] === null ? undefined : obj["name"] as string,
            obj["checkedAt"] === undefined || obj["checkedAt"] === null ? undefined : obj["checkedAt"] === undefined || obj["checkedAt"] === null ? undefined : obj["checkedAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return OwnIdentity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return OwnIdentity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#OwnIdentity'
    public baboonTypeIdentifier() {
        return OwnIdentity_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new OwnIdentity_JsonCodec())
    public static get instance(): OwnIdentity_JsonCodec {
        return OwnIdentity_JsonCodec.lazyInstance.value
    }
}

export class OwnIdentity_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: OwnIdentity, writer: BaboonBinWriter): void {
        if (this !== OwnIdentity_UEBACodec.lazyInstance.value) {
            OwnIdentity_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.provider);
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
                if (value.login === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.login);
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
                if (value.name === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.name);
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
                if (value.checkedAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.checkedAt);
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
            BinTools.writeString(writer, value.provider);
            BinTools.writeString(writer, value.label);
            if (value.login === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.login);
            }
            if (value.name === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.name);
            }
            if (value.checkedAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.checkedAt);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): OwnIdentity {
        if (this !== OwnIdentity_UEBACodec .lazyInstance.value) {
            return OwnIdentity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const provider = BinTools.readString(reader);
        const label = BinTools.readString(reader);
        const login = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const name = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const checkedAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new OwnIdentity(
            provider,
            label,
            login,
            name,
            checkedAt,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return OwnIdentity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return OwnIdentity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#OwnIdentity'
    public baboonTypeIdentifier() {
        return OwnIdentity_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new OwnIdentity_UEBACodec())
    public static get instance(): OwnIdentity_UEBACodec {
        return OwnIdentity_UEBACodec.lazyInstance.value
    }
}