import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Actor, Actor_JsonCodec, Actor_UEBACodec} from './Actor.js'
import {Capability, Capability_JsonCodec, Capability_UEBACodec} from './Capability.js'

export class Identity implements BaboonGeneratedLatest {
    private readonly _actor: Actor;
    private readonly _scopes: Array<string>;
    private readonly _capabilities: Array<Capability>;

    constructor(actor: Actor, scopes: Array<string>, capabilities: Array<Capability>) {
        this._actor = actor
        this._scopes = scopes
        this._capabilities = capabilities
    }

    public get actor(): Actor {
        return this._actor;
    }
    public get scopes(): Array<string> {
        return this._scopes;
    }
    public get capabilities(): Array<Capability> {
        return this._capabilities;
    }

    public toJSON(): Record<string, unknown> {
        return {
            actor: this._actor,
            scopes: this._scopes,
            capabilities: this._capabilities
        };
    }

    public with(overrides: {actor?: Actor; scopes?: Array<string>; capabilities?: Array<Capability>}): Identity {
        return new Identity(
            'actor' in overrides ? overrides.actor! : this._actor,
            'scopes' in overrides ? overrides.scopes! : this._scopes,
            'capabilities' in overrides ? overrides.capabilities! : this._capabilities
        );
    }

    public static fromPlain(obj: {actor: Actor; scopes: Array<string>; capabilities: Array<Capability>}): Identity {
        return new Identity(
            obj.actor,
            obj.scopes,
            obj.capabilities
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Identity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Identity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Identity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Identity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Identity.BaboonMinReaderVersions
    }
    public static jsonCodec(): Identity_JsonCodec {
        return Identity_JsonCodec.instance
    }
    public static binCodec(): Identity_UEBACodec {
        return Identity_UEBACodec.instance
    }
}

export class Identity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Identity): unknown {
        if (this !== Identity_JsonCodec.lazyInstance.value) {
          return Identity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "actor": Actor_JsonCodec.instance.encode(BaboonCodecContext.Default, value.actor),
            "scopes": Array.from(value.scopes),
            "capabilities": Array.from(value.capabilities).map(item => Capability_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Identity {
        if (this !== Identity_JsonCodec .lazyInstance.value) {
            return Identity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Identity (
            Actor_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["actor"]),
            (obj["scopes"] as unknown[]).map(item => item as string),
            (obj["capabilities"] as unknown[]).map(item => Capability_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Identity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Identity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_JsonCodec())
    public static get instance(): Identity_JsonCodec {
        return Identity_JsonCodec.lazyInstance.value
    }
}

export class Identity_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Identity, writer: BaboonBinWriter): void {
        if (this !== Identity_UEBACodec.lazyInstance.value) {
            Identity_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Actor_UEBACodec.instance.encode(ctx, value.actor, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                BinTools.writeString(buffer, item);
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
                BinTools.writeI32(buffer, Array.from(value.capabilities).length);
            for (const item of value.capabilities) {
                Capability_UEBACodec.instance.encode(ctx, item, buffer);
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
            Actor_UEBACodec.instance.encode(ctx, value.actor, writer);
            BinTools.writeI32(writer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                BinTools.writeString(writer, item);
            }
            BinTools.writeI32(writer, Array.from(value.capabilities).length);
            for (const item of value.capabilities) {
                Capability_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Identity {
        if (this !== Identity_UEBACodec .lazyInstance.value) {
            return Identity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const actor = Actor_UEBACodec.instance.decode(ctx, reader);
        const scopes = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const capabilities = Array.from({ length: BinTools.readCount(reader) }, () => Capability_UEBACodec.instance.decode(ctx, reader));
        return new Identity(
            actor,
            scopes,
            capabilities,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Identity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Identity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_UEBACodec())
    public static get instance(): Identity_UEBACodec {
        return Identity_UEBACodec.lazyInstance.value
    }
}