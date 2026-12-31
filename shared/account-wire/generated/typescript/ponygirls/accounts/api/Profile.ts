import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {OwnIdentity, OwnIdentity_JsonCodec, OwnIdentity_UEBACodec} from './OwnIdentity.js'
import {Permissions, Permissions_JsonCodec, Permissions_UEBACodec} from './Permissions.js'
import {TotpStatus, TotpStatus_JsonCodec, TotpStatus_UEBACodec} from './TotpStatus.js'
import {User, User_JsonCodec, User_UEBACodec} from './User.js'

export class Profile implements BaboonGeneratedLatest {
    private readonly _user: User;
    private readonly _source: string;
    private readonly _admin: boolean;
    private readonly _email: string | undefined;
    private readonly _totp: TotpStatus;
    private readonly _manage: Permissions;
    private readonly _identities: Array<OwnIdentity> | undefined;

    constructor(user: User, source: string, admin: boolean, email: string | undefined, totp: TotpStatus, manage: Permissions, identities: Array<OwnIdentity> | undefined) {
        this._user = user
        this._source = source
        this._admin = admin
        this._email = email
        this._totp = totp
        this._manage = manage
        this._identities = identities
    }

    public get user(): User {
        return this._user;
    }
    public get source(): string {
        return this._source;
    }
    public get admin(): boolean {
        return this._admin;
    }
    public get email(): string | undefined {
        return this._email;
    }
    public get totp(): TotpStatus {
        return this._totp;
    }
    public get manage(): Permissions {
        return this._manage;
    }
    public get identities(): Array<OwnIdentity> | undefined {
        return this._identities;
    }

    public toJSON(): Record<string, unknown> {
        return {
            user: this._user,
            source: this._source,
            admin: this._admin,
            email: this._email !== undefined ? this._email : undefined,
            totp: this._totp,
            manage: this._manage,
            identities: this._identities !== undefined ? this._identities : undefined
        };
    }

    public with(overrides: {user?: User; source?: string; admin?: boolean; email?: string | undefined; totp?: TotpStatus; manage?: Permissions; identities?: Array<OwnIdentity> | undefined}): Profile {
        return new Profile(
            'user' in overrides ? overrides.user! : this._user,
            'source' in overrides ? overrides.source! : this._source,
            'admin' in overrides ? overrides.admin! : this._admin,
            'email' in overrides ? overrides.email! : this._email,
            'totp' in overrides ? overrides.totp! : this._totp,
            'manage' in overrides ? overrides.manage! : this._manage,
            'identities' in overrides ? overrides.identities! : this._identities
        );
    }

    public static fromPlain(obj: {user: User; source: string; admin: boolean; email: string | undefined; totp: TotpStatus; manage: Permissions; identities: Array<OwnIdentity> | undefined}): Profile {
        return new Profile(
            obj.user,
            obj.source,
            obj.admin,
            obj.email,
            obj.totp,
            obj.manage,
            obj.identities
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Profile.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Profile.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Profile'
    public baboonTypeIdentifier() {
        return Profile.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Profile.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Profile.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Profile.BaboonMinReaderVersions
    }
    public static jsonCodec(): Profile_JsonCodec {
        return Profile_JsonCodec.instance
    }
    public static binCodec(): Profile_UEBACodec {
        return Profile_UEBACodec.instance
    }
}

export class Profile_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Profile): unknown {
        if (this !== Profile_JsonCodec.lazyInstance.value) {
          return Profile_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "user": User_JsonCodec.instance.encode(BaboonCodecContext.Default, value.user),
            "source": value.source,
            "admin": value.admin,
            "email": value.email === undefined ? null : value.email,
            "totp": TotpStatus_JsonCodec.instance.encode(BaboonCodecContext.Default, value.totp),
            "manage": Permissions_JsonCodec.instance.encode(BaboonCodecContext.Default, value.manage),
            "identities": value.identities === undefined ? null : Array.from(value.identities).map(item => OwnIdentity_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Profile {
        if (this !== Profile_JsonCodec .lazyInstance.value) {
            return Profile_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Profile (
            User_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["user"]),
            obj["source"] as string,
            obj["admin"] as boolean,
            obj["email"] === undefined || obj["email"] === null ? undefined : obj["email"] === undefined || obj["email"] === null ? undefined : obj["email"] as string,
            TotpStatus_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["totp"]),
            Permissions_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["manage"]),
            obj["identities"] === undefined || obj["identities"] === null ? undefined : obj["identities"] === undefined || obj["identities"] === null ? undefined : (obj["identities"] as unknown[]).map(item => OwnIdentity_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Profile_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Profile_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Profile'
    public baboonTypeIdentifier() {
        return Profile_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Profile_JsonCodec())
    public static get instance(): Profile_JsonCodec {
        return Profile_JsonCodec.lazyInstance.value
    }
}

export class Profile_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Profile, writer: BaboonBinWriter): void {
        if (this !== Profile_UEBACodec.lazyInstance.value) {
            Profile_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                User_UEBACodec.instance.encode(ctx, value.user, buffer);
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
                BinTools.writeString(buffer, value.source);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.admin);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
                TotpStatus_UEBACodec.instance.encode(ctx, value.totp, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                Permissions_UEBACodec.instance.encode(ctx, value.manage, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 7)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.identities === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, Array.from(value.identities).length);
                for (const item of value.identities) {
                    OwnIdentity_UEBACodec.instance.encode(ctx, item, buffer);
                }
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
            User_UEBACodec.instance.encode(ctx, value.user, writer);
            BinTools.writeString(writer, value.source);
            BinTools.writeBool(writer, value.admin);
            if (value.email === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.email);
            }
            TotpStatus_UEBACodec.instance.encode(ctx, value.totp, writer);
            Permissions_UEBACodec.instance.encode(ctx, value.manage, writer);
            if (value.identities === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, Array.from(value.identities).length);
                for (const item of value.identities) {
                    OwnIdentity_UEBACodec.instance.encode(ctx, item, writer);
                }
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Profile {
        if (this !== Profile_UEBACodec .lazyInstance.value) {
            return Profile_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const user = User_UEBACodec.instance.decode(ctx, reader);
        const source = BinTools.readString(reader);
        const admin = BinTools.readBool(reader);
        const email = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const totp = TotpStatus_UEBACodec.instance.decode(ctx, reader);
        const manage = Permissions_UEBACodec.instance.decode(ctx, reader);
        const identities = (!BinTools.readBool(reader) ? undefined : Array.from({ length: BinTools.readCount(reader) }, () => OwnIdentity_UEBACodec.instance.decode(ctx, reader)));
        return new Profile(
            user,
            source,
            admin,
            email,
            totp,
            manage,
            identities,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Profile_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Profile_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Profile'
    public baboonTypeIdentifier() {
        return Profile_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Profile_UEBACodec())
    public static get instance(): Profile_UEBACodec {
        return Profile_UEBACodec.lazyInstance.value
    }
}