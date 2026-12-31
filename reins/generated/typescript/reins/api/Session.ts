import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Presence, Presence_JsonCodec, Presence_UEBACodec} from './Presence.js'

export class Session implements BaboonGeneratedLatest {
    private readonly _route: string;
    private readonly _presence: Presence;

    constructor(route: string, presence: Presence) {
        this._route = route
        this._presence = presence
    }

    public get route(): string {
        return this._route;
    }
    public get presence(): Presence {
        return this._presence;
    }

    public toJSON(): Record<string, unknown> {
        return {
            route: this._route,
            presence: this._presence
        };
    }

    public with(overrides: {route?: string; presence?: Presence}): Session {
        return new Session(
            'route' in overrides ? overrides.route! : this._route,
            'presence' in overrides ? overrides.presence! : this._presence
        );
    }

    public static fromPlain(obj: {route: string; presence: Presence}): Session {
        return new Session(
            obj.route,
            obj.presence
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Session.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Session.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Session'
    public baboonTypeIdentifier() {
        return Session.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Session.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Session.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Session.BaboonMinReaderVersions
    }
    public static jsonCodec(): Session_JsonCodec {
        return Session_JsonCodec.instance
    }
    public static binCodec(): Session_UEBACodec {
        return Session_UEBACodec.instance
    }
}

export class Session_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Session): unknown {
        if (this !== Session_JsonCodec.lazyInstance.value) {
          return Session_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "route": value.route,
            "presence": Presence_JsonCodec.instance.encode(BaboonCodecContext.Default, value.presence),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Session {
        if (this !== Session_JsonCodec .lazyInstance.value) {
            return Session_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Session (
            obj["route"] as string,
            Presence_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["presence"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Session_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Session_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Session'
    public baboonTypeIdentifier() {
        return Session_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Session_JsonCodec())
    public static get instance(): Session_JsonCodec {
        return Session_JsonCodec.lazyInstance.value
    }
}

export class Session_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Session, writer: BaboonBinWriter): void {
        if (this !== Session_UEBACodec.lazyInstance.value) {
            Session_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.route);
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
                Presence_UEBACodec.instance.encode(ctx, value.presence, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.route);
            Presence_UEBACodec.instance.encode(ctx, value.presence, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Session {
        if (this !== Session_UEBACodec .lazyInstance.value) {
            return Session_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const route = BinTools.readString(reader);
        const presence = Presence_UEBACodec.instance.decode(ctx, reader);
        return new Session(
            route,
            presence,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Session_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Session_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Session'
    public baboonTypeIdentifier() {
        return Session_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Session_UEBACodec())
    public static get instance(): Session_UEBACodec {
        return Session_UEBACodec.lazyInstance.value
    }
}