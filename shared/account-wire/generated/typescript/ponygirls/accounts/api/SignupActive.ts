import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {User, User_JsonCodec, User_UEBACodec} from './User.js'

export class SignupActive implements BaboonGeneratedLatest {
    private readonly _status: string;
    private readonly _user: User;

    constructor(status: string, user: User) {
        this._status = status
        this._user = user
    }

    public get status(): string {
        return this._status;
    }
    public get user(): User {
        return this._user;
    }

    public toJSON(): Record<string, unknown> {
        return {
            status: this._status,
            user: this._user
        };
    }

    public with(overrides: {status?: string; user?: User}): SignupActive {
        return new SignupActive(
            'status' in overrides ? overrides.status! : this._status,
            'user' in overrides ? overrides.user! : this._user
        );
    }

    public static fromPlain(obj: {status: string; user: User}): SignupActive {
        return new SignupActive(
            obj.status,
            obj.user
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignupActive.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignupActive.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignupActive'
    public baboonTypeIdentifier() {
        return SignupActive.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SignupActive.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SignupActive.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SignupActive.BaboonMinReaderVersions
    }
    public static jsonCodec(): SignupActive_JsonCodec {
        return SignupActive_JsonCodec.instance
    }
    public static binCodec(): SignupActive_UEBACodec {
        return SignupActive_UEBACodec.instance
    }
}

export class SignupActive_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SignupActive): unknown {
        if (this !== SignupActive_JsonCodec.lazyInstance.value) {
          return SignupActive_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "status": value.status,
            "user": User_JsonCodec.instance.encode(BaboonCodecContext.Default, value.user),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SignupActive {
        if (this !== SignupActive_JsonCodec .lazyInstance.value) {
            return SignupActive_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SignupActive (
            obj["status"] as string,
            User_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["user"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignupActive_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignupActive_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignupActive'
    public baboonTypeIdentifier() {
        return SignupActive_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignupActive_JsonCodec())
    public static get instance(): SignupActive_JsonCodec {
        return SignupActive_JsonCodec.lazyInstance.value
    }
}

export class SignupActive_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SignupActive, writer: BaboonBinWriter): void {
        if (this !== SignupActive_UEBACodec.lazyInstance.value) {
            SignupActive_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.status);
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
                User_UEBACodec.instance.encode(ctx, value.user, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.status);
            User_UEBACodec.instance.encode(ctx, value.user, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SignupActive {
        if (this !== SignupActive_UEBACodec .lazyInstance.value) {
            return SignupActive_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const status = BinTools.readString(reader);
        const user = User_UEBACodec.instance.decode(ctx, reader);
        return new SignupActive(
            status,
            user,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignupActive_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignupActive_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignupActive'
    public baboonTypeIdentifier() {
        return SignupActive_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignupActive_UEBACodec())
    public static get instance(): SignupActive_UEBACodec {
        return SignupActive_UEBACodec.lazyInstance.value
    }
}