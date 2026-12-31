import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {User, User_JsonCodec, User_UEBACodec} from './User.js'

export class SignedIn implements BaboonGeneratedLatest {
    private readonly _user: User;

    constructor(user: User) {
        this._user = user
    }

    public get user(): User {
        return this._user;
    }

    public toJSON(): Record<string, unknown> {
        return {
            user: this._user
        };
    }

    public with(overrides: {user?: User}): SignedIn {
        return new SignedIn(
            'user' in overrides ? overrides.user! : this._user
        );
    }

    public static fromPlain(obj: {user: User}): SignedIn {
        return new SignedIn(
            obj.user
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignedIn.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignedIn.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignedIn'
    public baboonTypeIdentifier() {
        return SignedIn.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SignedIn.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SignedIn.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SignedIn.BaboonMinReaderVersions
    }
    public static jsonCodec(): SignedIn_JsonCodec {
        return SignedIn_JsonCodec.instance
    }
    public static binCodec(): SignedIn_UEBACodec {
        return SignedIn_UEBACodec.instance
    }
}

export class SignedIn_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SignedIn): unknown {
        if (this !== SignedIn_JsonCodec.lazyInstance.value) {
          return SignedIn_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "user": User_JsonCodec.instance.encode(BaboonCodecContext.Default, value.user),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SignedIn {
        if (this !== SignedIn_JsonCodec .lazyInstance.value) {
            return SignedIn_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SignedIn (
            User_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["user"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignedIn_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignedIn_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignedIn'
    public baboonTypeIdentifier() {
        return SignedIn_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignedIn_JsonCodec())
    public static get instance(): SignedIn_JsonCodec {
        return SignedIn_JsonCodec.lazyInstance.value
    }
}

export class SignedIn_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SignedIn, writer: BaboonBinWriter): void {
        if (this !== SignedIn_UEBACodec.lazyInstance.value) {
            SignedIn_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            User_UEBACodec.instance.encode(ctx, value.user, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SignedIn {
        if (this !== SignedIn_UEBACodec .lazyInstance.value) {
            return SignedIn_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const user = User_UEBACodec.instance.decode(ctx, reader);
        return new SignedIn(
            user,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SignedIn_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return SignedIn_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#SignedIn'
    public baboonTypeIdentifier() {
        return SignedIn_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SignedIn_UEBACodec())
    public static get instance(): SignedIn_UEBACodec {
        return SignedIn_UEBACodec.lazyInstance.value
    }
}